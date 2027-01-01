package com.dskapp.data.work

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.dskapp.MainActivity
import com.dskapp.R
import com.dskapp.data.log.ErrorLog
import com.dskapp.data.schedule.ScheduleNotifier
import com.dskapp.di.ServiceLocator
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.sample
import kotlinx.coroutines.launch

/**
 * Keeps the app alive and shows progress while [WorkRunner] has jobs. It does no work itself:
 * the jobs belong to the runner and go on for as long as the process lives.
 */
class WorkService : Service() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var wakeLock: PowerManager.WakeLock? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        ensureChannels(this)
        showForeground(notification("작업을 준비하고 있습니다", 0, 0))
        wakeLock = (getSystemService(Context.POWER_SERVICE) as PowerManager)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "dsk:work")
            .apply { setReferenceCounted(false) }
        watch()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_PAUSE) {
            scope.launch { ServiceLocator.work(this@WorkService).pauseAll("알림에서 멈췄습니다.") }
        }
        wakeLock?.acquire(WAKE_LOCK_MS)
        return START_NOT_STICKY
    }

    @OptIn(FlowPreview::class)
    private fun watch() {
        val runner = ServiceLocator.work(this)
        scope.launch {
            combine(runner.active, runner.observeAll()) { active, items -> active to items }
                .sample(NOTIFY_MS)
                .collect { (active, items) ->
                    if (active == 0) {
                        stopSelf()
                        return@collect
                    }
                    wakeLock?.acquire(WAKE_LOCK_MS)
                    val running = items.filter { it.workState == WorkState.RUNNING }
                    val first = running.firstOrNull() ?: return@collect
                    val waiting = items.count { it.workState == WorkState.QUEUED }
                    val text = listOfNotNull(
                        first.status,
                        "외 ${running.size - 1}개 진행 중".takeIf { running.size > 1 },
                        "${waiting}개 대기".takeIf { waiting > 0 }
                    ).joinToString(" · ")
                    runCatching {
                        NotificationManagerCompat.from(this@WorkService)
                            .notify(NOTIFICATION_ID, notification(first.title, first.done, first.total, text))
                    }
                }
        }
    }

    /** Android 15 stops this kind of service after six hours a day. */
    override fun onTimeout(startId: Int, fgsType: Int) {
        ServiceLocator.appScope.launch {
            ServiceLocator.work(this@WorkService)
                .pauseAll("안드로이드가 정한 하루 백그라운드 시간(6시간)을 다 써서 멈췄습니다. 앱을 열고 이어서 진행해 주세요.")
        }
        stopSelf()
    }

    override fun onDestroy() {
        scope.cancel()
        wakeLock?.let { if (it.isHeld) it.release() }
        super.onDestroy()
    }

    private fun showForeground(notification: Notification) {
        val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC else 0
        runCatching { ServiceCompat.startForeground(this, NOTIFICATION_ID, notification, type) }
            .onFailure {
                // The daily time is used up or the app is in the background; jobs still run while it is open.
                ErrorLog.record("work", "foreground service refused: ${it.message}", it)
                stopSelf()
            }
    }

    private fun notification(title: String, done: Int, total: Int, text: String? = null): Notification {
        val pause = PendingIntent.getService(
            this, 1, Intent(this, WorkService::class.java).setAction(ACTION_PAUSE), PendingIntent.FLAG_IMMUTABLE
        )
        return NotificationCompat.Builder(this, CHANNEL_PROGRESS)
            .setSmallIcon(R.drawable.ic_shortcut_chat)
            .setContentTitle(title)
            .setContentText(text)
            .setProgress(total, done, total == 0)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(openApp(this))
            .addAction(0, "모두 멈춤", pause)
            .build()
    }

    companion object {
        private const val ACTION_PAUSE = "com.dskapp.work.PAUSE"
        private const val CHANNEL_PROGRESS = "work_progress"
        private const val CHANNEL_RESULT = "work_result"
        private const val NOTIFICATION_ID = 7001
        private const val NOTIFY_MS = 1_000L
        private const val WAKE_LOCK_MS = 10 * 60 * 1000L

        /** Starting is refused while the app is in the background; the jobs then run without it. */
        fun start(context: Context) {
            runCatching { ContextCompat.startForegroundService(context, Intent(context, WorkService::class.java)) }
                .onFailure { ErrorLog.record("work", "service start refused: ${it.message}", it) }
        }

        fun notifyFinished(context: Context, item: WorkItem) {
            if (!ScheduleNotifier.canNotify(context)) return
            ensureChannels(context)
            val text = when (item.workState) {
                WorkState.DONE -> item.status ?: "작업을 마쳤습니다."
                WorkState.REVIEW -> "계획을 확인하고 시작을 눌러 주세요."
                else -> item.error ?: item.workState.label
            }
            val builder = NotificationCompat.Builder(context, CHANNEL_RESULT)
                .setSmallIcon(R.drawable.ic_shortcut_chat)
                .setContentTitle("${item.title} · ${item.workState.label}")
                .setContentText(text)
                .setStyle(NotificationCompat.BigTextStyle().bigText(text))
                .setAutoCancel(true)
                .setContentIntent(openApp(context))
            runCatching { NotificationManagerCompat.from(context).notify("work", item.id.toInt(), builder.build()) }
        }

        private fun openApp(context: Context): PendingIntent = PendingIntent.getActivity(
            context, 2, Intent(context, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE
        )

        private fun ensureChannels(context: Context) {
            val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            manager.createNotificationChannel(
                NotificationChannel(CHANNEL_PROGRESS, "진행 중인 작업", NotificationManager.IMPORTANCE_LOW)
            )
            manager.createNotificationChannel(
                NotificationChannel(CHANNEL_RESULT, "작업 결과", NotificationManager.IMPORTANCE_DEFAULT)
            )
        }
    }
}
