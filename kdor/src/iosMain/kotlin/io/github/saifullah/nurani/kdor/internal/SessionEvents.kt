package io.github.saifullah.nurani.kdor.internal

import platform.Foundation.NSLock
import platform.darwin.DISPATCH_TIME_NOW
import platform.darwin.dispatch_after
import platform.darwin.dispatch_async
import platform.darwin.dispatch_queue_t
import platform.darwin.dispatch_time
import kotlin.time.Duration
import kotlin.time.TimeMark
import kotlin.time.TimeSource

/**
 * iOS asks whether a session has handled all of its events, and the session says when it has. Both can come first.
 *
 * @param patience After this time iOS gets its answer in any case. When nothing is left to download, nobody opens the session,
 * so it never says anything.
 * @param queue Where the answers are given.
 */
internal class SessionEvents(
    private val patience: Duration,
    private val queue: dispatch_queue_t,
    private val timeSource: TimeSource = TimeSource.Monotonic,
) {
    private class Question(val identifier: String, val answer: () -> Unit)

    private val lock = NSLock()
    private val questions = mutableListOf<Question>()

    /** Sessions that were faster than iOS, and when that was. */
    private val finished = mutableMapOf<String, TimeMark>()

    fun ask(identifier: String, answer: () -> Unit) {
        val question = Question(identifier, answer)
        val isFinished = lock.use {
            // If it was long ago, it was about other downloads.
            val isFinished = finished.remove(identifier).let { it != null && it.elapsedNow() < patience }
            if (!isFinished) questions += question
            isFinished
        }
        if (isFinished) return dispatch_async(queue, answer)
        dispatch_after(dispatch_time(DISPATCH_TIME_NOW, patience.inWholeNanoseconds), queue) {
            if (lock.use { questions.remove(question) }) answer()
        }
    }

    fun finish(identifier: String) {
        val answered = lock.use {
            val answered = questions.filter { it.identifier == identifier }
            questions -= answered.toSet()
            if (answered.isEmpty()) finished[identifier] = timeSource.markNow()
            answered
        }
        answered.forEach { dispatch_async(queue, it.answer) }
    }
}
