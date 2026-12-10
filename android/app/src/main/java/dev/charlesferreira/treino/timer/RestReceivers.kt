package dev.charlesferreira.treino.timer

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import kotlinx.coroutines.launch

/**
 * Notification buttons. Adjusts the store, tells the service about the new end and refreshes the notification
 * without opening the app. Runs in a fresh process just as well, since everything is in the store.
 */
class RestActionReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        Log.i(RestLog.TAG, "action ${intent.action}")
        when (intent.action) {
            ACTION_MINUS_15 -> RestTimer.adjust(context, -15_000)
            ACTION_PLUS_15 -> RestTimer.adjust(context, 15_000)
            ACTION_PLUS_30 -> RestTimer.adjust(context, 30_000)
            ACTION_SKIP -> {
                RestTimer.skip(context)
                async { RestTimer.restOverHandler.onRestOver(context) }
            }
            ACTION_LOG_SET -> {
                val state = RestTimerStore(context).load()
                async { RestTimer.setLogHandler.onLogSet(context, state) }
            }
        }
    }

    /** Room work off the main thread; goAsync keeps the process up until it is done (≤ 10 s). */
    private fun async(block: suspend () -> Unit) {
        val pending = goAsync()
        RestTimer.handlerScope.launch {
            try {
                block()
            } catch (e: Exception) {
                Log.e(RestLog.TAG, "notification action failed", e)
            } finally {
                pending.finish()
            }
        }
    }

    companion object {
        const val ACTION_MINUS_15 = "dev.charlesferreira.treino.timer.MINUS_15"
        const val ACTION_PLUS_15 = "dev.charlesferreira.treino.timer.PLUS_15"
        const val ACTION_PLUS_30 = "dev.charlesferreira.treino.timer.PLUS_30"
        const val ACTION_SKIP = "dev.charlesferreira.treino.timer.SKIP"
        const val ACTION_LOG_SET = "dev.charlesferreira.treino.timer.LOG_SET"
    }
}

/**
 * After a reboot or an app update the system has killed the service. Both broadcasts allow a
 * foreground service start, and Android 15+ refuses it from BOOT_COMPLETED only for some types,
 * not specialUse, so the service comes straight back (and rings at once if the end has passed).
 */
class RestRestoreReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val store = RestTimerStore(context)
        val state = store.load()
        val now = System.currentTimeMillis()
        Log.i(RestLog.TAG, "restore on ${intent.action}: state=${state != null} finished=${state?.finished}")
        if (state == null || state.finished) return
        if (now - state.endsAtMs > STALE_MS) {
            // A rest that ended long ago while the phone was off: ringing now would be wrong.
            store.save(state.copy(finished = true))
            Log.i(RestLog.TAG, "rest ended ${now - state.endsAtMs} ms ago, marked finished without alert")
        } else {
            try {
                context.startForegroundService(RestTimerService.resumeIntent(context))
            } catch (e: IllegalStateException) {
                Log.e(RestLog.TAG, "could not bring the rest service back on ${intent.action}", e)
            }
        }
    }

    private companion object {
        const val STALE_MS = 60_000L
    }
}
