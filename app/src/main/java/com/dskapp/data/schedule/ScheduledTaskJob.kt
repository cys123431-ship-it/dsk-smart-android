package com.dskapp.data.schedule

import kotlinx.coroutines.CancellationException
import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import android.os.Build
import android.os.PersistableBundle
import com.dskapp.data.log.ErrorLog
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/**
 * Runs one scheduled task. JobScheduler is used instead of WorkManager so no new
 * dependency is needed while still surviving Doze via expedited / deadline hints.
 */
class ScheduledTaskJob : JobService() {

    private var scope: CoroutineScope? = null

    override fun onStartJob(params: JobParameters): Boolean {
        val taskId = params.extras.getString(EXTRA_TASK_ID)
        if (taskId.isNullOrEmpty()) {
            jobFinished(params, false)
            return false
        }
        val jobScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        scope = jobScope
        jobScope.launch {
            val repository = ScheduleRepository.get(applicationContext)
            val task = repository.get(taskId)
            if (task == null) {
                jobFinished(params, false)
                return@launch
            }
            val attempt = params.extras.getInt(EXTRA_ATTEMPT, 0)
            // The phone agent may already have done part of its work, so it is never started again by itself.
            val mayRetry = attempt < task.retries && !task.usePhoneAgent
            ScheduledTaskRunner.run(applicationContext, taskId, keepFailure = !mayRetry)
                .onSuccess { outcome ->
                    repository.markRun(taskId, System.currentTimeMillis(), null, outcome.conversationId)
                    if (outcome.conditionMet) {
                        ScheduleNotifier.notifyResult(applicationContext, task.copy(conversationId = outcome.conversationId), outcome)
                    }
                }
                .onFailure { error ->
                    if (mayRetry && error !is CancellationException) {
                        ErrorLog.record("schedule", "task ${task.name} failed, attempt ${attempt + 1}", error)
                        enqueue(applicationContext, taskId, attempt + 1)
                        return@onFailure
                    }
                    val message = if (error is CancellationException) {
                        "안드로이드가 실행을 중간에 멈췄습니다."
                    } else {
                        error.message ?: error.javaClass.simpleName
                    }
                    repository.markRun(taskId, System.currentTimeMillis(), message, null)
                    ErrorLog.record("schedule", "task ${task.name} failed", error)
                    ScheduleNotifier.notifyFailure(applicationContext, task, message)
                }
            jobFinished(params, false)
        }
        return true
    }

    override fun onStopJob(params: JobParameters): Boolean {
        scope?.cancel()
        scope = null
        return false
    }

    companion object {
        private const val JOB_ID_BASE = 40_000
        private const val EXTRA_TASK_ID = "task_id"
        private const val EXTRA_ATTEMPT = "attempt"
        private const val RETRY_MINUTES = 5L

        /** [attempt] above 0 waits some minutes first, longer each time. */
        fun enqueue(context: Context, taskId: String, attempt: Int = 0) {
            val task = ScheduleRepository.get(context).get(taskId)
            val appContext = context.applicationContext
            val scheduler = appContext.getSystemService(Context.JOB_SCHEDULER_SERVICE) as JobScheduler

            val extras = PersistableBundle().apply {
                putString(EXTRA_TASK_ID, taskId)
                putInt(EXTRA_ATTEMPT, attempt)
            }
            val network = if (task?.onlyOnWifi == true) JobInfo.NETWORK_TYPE_UNMETERED else JobInfo.NETWORK_TYPE_ANY
            // An expedited job accepts neither a delay nor the charging condition.
            val plain = attempt > 0 || task?.onlyWhenCharging == true
            // The same job number would replace, and so stop, the run that is asking for the retry.
            val jobId = JOB_ID_BASE + ((taskId.hashCode() * 31 + attempt) and 0x3FFFFFFF)
            val builder = JobInfo.Builder(jobId, ComponentName(appContext, ScheduledTaskJob::class.java))
                .setRequiredNetworkType(network)
                .setRequiresCharging(task?.onlyWhenCharging == true)
                .setExtras(extras)
            if (attempt > 0) builder.setMinimumLatency(RETRY_MINUTES * 60_000L * attempt)
            if (plain) {
                // Runs as soon as its conditions are met.
            } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                builder.setExpedited(true)
            } else {
                builder.setOverrideDeadline(0)
            }

            val result = runCatching { scheduler.schedule(builder.build()) }.getOrNull()
            if (result != JobScheduler.RESULT_SUCCESS) {
                // Expedited quota may be exhausted; a plain job is better than none.
                val fallback = JobInfo.Builder(jobId, ComponentName(appContext, ScheduledTaskJob::class.java))
                    .setRequiredNetworkType(network)
                    .setRequiresCharging(task?.onlyWhenCharging == true)
                    .setExtras(extras)
                    .build()
                runCatching { scheduler.schedule(fallback) }
            }
        }
    }
}
