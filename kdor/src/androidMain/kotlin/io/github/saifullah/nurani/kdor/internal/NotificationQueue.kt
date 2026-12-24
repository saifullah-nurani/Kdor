package io.github.saifullah.nurani.kdor.internal

import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Makes a short pause between two notifications.
 *
 * When an app sends more than five per second, Android ignores updates without a word. A complete download could then look
 * unfinished for ever. So they wait here for their turn. If there is something newer for the same notification meanwhile, only
 * that is shown.
 */
internal class NotificationQueue(
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default),
    private val onError: (Exception) -> Unit = { Log.w("Kdor", "A notification could not be shown", it) },
) {
    private class Waiting(val state: Any?, val show: () -> Unit)

    /** In the order of their arrival. Something newer takes the place of the old one. */
    private val waiting = linkedMapOf<String, Waiting>()

    /** What was shown last. */
    private val states = mutableMapOf<String, Any>()
    private var isPausing = false
    private var onEmpty: (() -> Unit)? = null

    /**
     * @param state When it is another one than the last time, or null, the notification goes first. Otherwise it is only
     * about progress.
     */
    fun show(key: String, state: Any?, show: () -> Unit): Unit = synchronized(this) {
        waiting[key] = Waiting(state, show)
        showNext()
    }

    fun hide(key: String, hide: () -> Unit): Unit = synchronized(this) {
        waiting -= key
        states -= key
        hide()
        showNext()
    }

    /** Does this once, as soon as nothing waits any more. It takes the place of an earlier action. */
    fun whenEmpty(action: () -> Unit): Unit = synchronized(this) {
        onEmpty = action
        showNext()
    }

    private fun showNext() {
        if (!isPausing && waiting.isNotEmpty()) {
            val (key, next) = waiting.entries.firstOrNull { it.value.state == null || it.value.state != states[it.key] } ?: waiting.entries.first()
            waiting -= key
            if (next.state == null) states -= key else states[key] = next.state
            pause()
            try {
                next.show()
            } catch (e: Exception) {
                onError(e)
            }
        }
        if (waiting.isEmpty()) {
            val action = onEmpty
            onEmpty = null
            action?.invoke()
        }
    }

    private fun pause() {
        isPausing = true
        scope.launch {
            delay(PAUSE_MILLIS)
            synchronized(this@NotificationQueue) {
                isPausing = false
                showNext()
            }
        }
    }

    private companion object {
        /** Leaves some room for other notifications of the app. */
        const val PAUSE_MILLIS = 300L
    }
}
