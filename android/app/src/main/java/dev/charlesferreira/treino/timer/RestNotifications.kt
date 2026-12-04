package dev.charlesferreira.treino.timer

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.util.Log
import dev.charlesferreira.treino.MainActivity
import dev.charlesferreira.treino.R

/**
 * Builds the two timer notifications: the ongoing one while resting (FGS, low channel, a
 * countdown chronometer the system ticks by itself) and the heads-up at the end (high channel,
 * no channel sound: the sound is ours).
 */
/** What the between-sets notification shows. [next] is "A seguir: Rosca martelo, série 2 de 2, 16 × 10". */
data class WorkoutOngoing(
    val workoutName: String,
    val startedAtMs: Long,
    val progress: WorkoutProgress,
    val next: String,
    val canLog: Boolean,
)

class RestNotifications(private val context: Context) {

    private val manager = context.getSystemService(NotificationManager::class.java)

    fun createChannels() {
        val rest = NotificationChannel(CHANNEL_REST, "Descanso", NotificationManager.IMPORTANCE_LOW).apply {
            setShowBadge(false)
        }
        val done = NotificationChannel(CHANNEL_DONE, "Fim do descanso", NotificationManager.IMPORTANCE_HIGH).apply {
            setSound(null, null)
            enableVibration(false)
            setShowBadge(false)
            lockscreenVisibility = Notification.VISIBILITY_PUBLIC
        }
        manager.createNotificationChannels(listOf(rest, done))
    }

    fun ongoing(state: RestState, now: Long = System.currentTimeMillis()): Notification {
        val builder = Notification.Builder(context, CHANNEL_REST)
            .setSmallIcon(R.drawable.ic_notification)
            .setColor(ORANGE)
            .setContentTitle(beforeClock("Descanso"))
            .setContentText("${state.exerciseName}, ${state.setLabel}, ${state.target}")
            .setContentIntent(openIntent())
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setCategory(Notification.CATEGORY_STOPWATCH)
            .setVisibility(Notification.VISIBILITY_PUBLIC)
            .setShowWhen(true)
            .setWhen(state.endsAtMs)
            .setUsesChronometer(true)
            .setChronometerCountDown(true)
            .addAction(action("−15s", RestActionReceiver.ACTION_MINUS_15))
            .addAction(action("+15s", RestActionReceiver.ACTION_PLUS_15))
            .addAction(action("Pular", RestActionReceiver.ACTION_SKIP))
        if (Build.VERSION.SDK_INT >= 31) {
            builder.setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE)
        }
        applyRestBar(builder, state, now)
        return builder.build()
    }

    /**
     * The rest itself as one bar that empties, ticked by [RestTimerService] once a second. The
     * workout's per-exercise segments stay on the between-sets notification.
     */
    private fun applyRestBar(builder: Notification.Builder, state: RestState, now: Long) {
        val total = (state.totalMs / 1000).toInt().coerceAtLeast(1)
        val left = ((state.remainingMs(now) + 999) / 1000).toInt().coerceIn(0, total)
        if (Build.VERSION.SDK_INT >= 36) {
            builder.setStyle(
                Notification.ProgressStyle()
                    .setStyledByProgress(true)
                    .setProgressSegments(listOf(Notification.ProgressStyle.Segment(total).setColor(ORANGE)))
                    .setProgress(left),
            )
            requestPromotion(builder)
        } else {
            builder.setProgress(total, left, false)
        }
    }

    fun done(state: RestState): Notification {
        val builder = Notification.Builder(context, CHANNEL_DONE)
            .setSmallIcon(R.drawable.ic_notification)
            .setColor(ORANGE)
            .setColorized(true)
            .setContentTitle("Hora da série ${state.setNumber}")
            .setContentText("${state.exerciseName} ${state.target}")
            .setSubText(state.workoutName)
            .setContentIntent(openIntent())
            .setAutoCancel(true)
            .setCategory(Notification.CATEGORY_ALARM)
            .setVisibility(Notification.VISIBILITY_PUBLIC)
            .setShowWhen(true)
            .setTimeoutAfter(DONE_TIMEOUT_MS)
            .addAction(action("+30s", RestActionReceiver.ACTION_PLUS_30))
            .addAction(Notification.Action.Builder(null, "Abrir", openIntent()).build())
        applyProgress(builder, state.progress, promote = false)
        return builder.build()
    }

    /** "Registrar série": logs the next set from the notification and starts the next rest. */
    fun logSetAction(): Notification.Action = action("Registrar série", RestActionReceiver.ACTION_LOG_SET)

    /**
     * Between sets (`android-shade`, "Entre séries"): the workout, X/Y sets, the workout clock counting
     * up from the start, and the next set. A plain ongoing notification, not a foreground service:
     * "Registrar série" is a broadcast that works with the app closed (see docs/PROGRESS.md).
     */
    fun workout(info: WorkoutOngoing): Notification {
        val builder = Notification.Builder(context, CHANNEL_REST)
            .setSmallIcon(R.drawable.ic_notification)
            .setColor(ORANGE)
            .setContentTitle(beforeClock("${info.workoutName}, ${info.progress.setsDone}/${info.progress.totalSets}"))
            .setContentText(info.next)
            .setContentIntent(openIntent())
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setCategory(if (Build.VERSION.SDK_INT >= 31) Notification.CATEGORY_WORKOUT else Notification.CATEGORY_PROGRESS)
            .setVisibility(Notification.VISIBILITY_PUBLIC)
            .setShowWhen(true)
            .setWhen(info.startedAtMs)
            .setUsesChronometer(true)
        if (info.canLog) builder.addAction(logSetAction())
        builder.addAction(Notification.Action.Builder(null, "Abrir", openIntent()).build())
        applyProgress(builder, info.progress, promote = true)
        return builder.build()
    }

    fun notifyWorkout(info: WorkoutOngoing) = manager.notify(ID_WORKOUT, workout(info))

    fun cancelWorkout() = manager.cancel(ID_WORKOUT)

    fun notifyOngoing(state: RestState) = manager.notify(ID_REST, ongoing(state))

    fun notifyDone(state: RestState) = manager.notify(ID_DONE, done(state))

    fun cancelDone() = manager.cancel(ID_DONE)

    fun cancelOngoing() = manager.cancel(ID_REST)

    /** Android 16 ProgressStyle with one segment per exercise; a single plain bar below API 36. */
    private fun applyProgress(builder: Notification.Builder, progress: WorkoutProgress, promote: Boolean) {
        if (progress.totalSets == 0) return
        if (Build.VERSION.SDK_INT >= 36) {
            val style = Notification.ProgressStyle()
                .setStyledByProgress(true)
                .setProgressSegments(
                    RestProgress.segments(progress).map { Notification.ProgressStyle.Segment(it.length).setColor(ORANGE) },
                )
                .setProgress(RestProgress.position(progress))
            builder.setStyle(style)
            if (promote) requestPromotion(builder)
        } else {
            builder.setProgress(progress.totalSets, RestProgress.position(progress), false)
        }
    }

    /**
     * Live Update (Now Bar on One UI). Builder.setRequestPromotedOngoing is API 36.1; on 36.0 the
     * same request is the extra, which the 36.1 builder writes too.
     */
    private fun requestPromotion(builder: Notification.Builder) {
        if (Build.VERSION.SDK_INT_FULL >= Build.VERSION_CODES_FULL.BAKLAVA_1) {
            builder.setRequestPromotedOngoing(true)
        } else {
            builder.addExtras(Bundle().apply { putBoolean(EXTRA_REQUEST_PROMOTED_ONGOING, true) })
        }
    }

    fun logPromotionState(notification: Notification) {
        if (Build.VERSION.SDK_INT < 36) return
        val canPost = manager.canPostPromotedNotifications()
        Log.i(
            RestLog.TAG,
            "promotion: canPostPromoted=$canPost promotable=${notification.hasPromotableCharacteristics()} " +
                "flagPromoted=${notification.flags and Notification.FLAG_PROMOTED_ONGOING != 0}",
        )
    }

    private fun openIntent(): PendingIntent = PendingIntent.getActivity(
        context, REQUEST_OPEN,
        // "Abrir" and a tap on the notification land on the exercise up next (OpenNext).
        Intent(context, MainActivity::class.java)
            .setAction(dev.charlesferreira.treino.ui.today.OpenNext.ACTION)
            .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
    )

    private fun action(label: String, action: String): Notification.Action {
        val intent = Intent(context, RestActionReceiver::class.java).setAction(action)
        val pending = PendingIntent.getBroadcast(
            context, action.hashCode(), intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        return Notification.Action.Builder(null, label, pending).build()
    }

    companion object {
        const val CHANNEL_REST = "rest"
        const val CHANNEL_DONE = "rest_done"
        const val ID_REST = 1
        const val ID_DONE = 2
        const val ID_WORKOUT = 3
        const val ORANGE = 0xFFFF7A45.toInt()
        private const val REQUEST_OPEN = 1
        private const val DONE_TIMEOUT_MS = 10 * 60_000L
        private const val EXTRA_REQUEST_PROMOTED_ONGOING = "android.requestPromotedOngoing"
    }

    /**
     * One UI draws the chronometer right after the title, with no gap ("3/1603:58"); other
     * notifications get one before their time. An em space gives it the same air. Stock Android
     * draws the chronometer in the header, where the trailing space shows nothing.
     */
    private fun beforeClock(title: String) = title + "\u2003"
}
