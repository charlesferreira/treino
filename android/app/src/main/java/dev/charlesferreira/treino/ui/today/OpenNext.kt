package dev.charlesferreira.treino.ui.today

import android.content.Intent
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * "Abrir" in a rest notification: the app opens on the exercise the notification named, the next
 * one not done ([nextUp]), whether it was in front, in the background or closed. [MainActivity]
 * hands the intent here; the workout screen takes the request and clears it.
 */
object OpenNext {
    const val ACTION = "dev.charlesferreira.treino.OPEN_NEXT"

    private val _pending = MutableStateFlow(false)
    val pending: StateFlow<Boolean> = _pending

    fun handle(intent: Intent?) {
        if (intent?.action == ACTION) _pending.value = true
    }

    fun consumed() {
        _pending.value = false
    }
}
