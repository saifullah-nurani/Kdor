package io.github.saifullah.nurani.kdor

import io.github.saifullah.nurani.kdor.internal.SessionEvents
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import platform.darwin.dispatch_queue_create
import platform.darwin.dispatch_sync
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TestTimeSource

class SessionEventsTest {

    private val queue = dispatch_queue_create("kdor tests", null)
    private val time = TestTimeSource()
    private val events = SessionEvents(patience = 1.minutes, queue, time)
    private val answers = mutableListOf<String>()

    private fun SessionEvents.ask(identifier: String) = ask(identifier) { answers += identifier }

    private fun assertAnswers(vararg expected: String) {
        // Everything before this is done then, because the queue does one thing after the other.
        dispatch_sync(queue) {}
        assertEquals(expected.toList(), answers)
    }

    @Test
    fun answersWhenSessionIsDone() {
        events.ask("a")
        events.ask("b")
        assertAnswers()
        events.finish("b")
        assertAnswers("b")
        events.finish("a")
        assertAnswers("b", "a")
    }

    @Test
    fun answersAtOnceWhenSessionWasFaster() {
        events.finish("a")
        time += 59.seconds
        events.ask("b")
        events.ask("a")
        assertAnswers("a")
        // That was the answer to one question. The next one is about new downloads.
        events.ask("a")
        assertAnswers("a")
    }

    @Test
    fun forgetsWhatWasLongAgo() {
        events.finish("a")
        time += 1.minutes
        events.ask("a")
        assertAnswers()
        events.finish("a")
        assertAnswers("a")
    }

    @Test
    fun answersEveryQuestion() {
        events.ask("a")
        events.ask("a")
        events.finish("a")
        assertAnswers("a", "a")
    }

    @Test
    fun answersAlsoWhenNobodyOpensTheSession() = runBlocking {
        val events = SessionEvents(patience = 50.milliseconds, queue)
        events.ask("a")
        withTimeout(10.seconds) {
            var isAnswered = false
            while (!isAnswered) {
                delay(20.milliseconds)
                dispatch_sync(queue) { isAnswered = answers.isNotEmpty() }
            }
        }
        // iOS ends an app that answers twice.
        events.finish("a")
        assertAnswers("a")
    }
}
