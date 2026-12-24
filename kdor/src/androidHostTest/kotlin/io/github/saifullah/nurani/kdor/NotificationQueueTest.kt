package io.github.saifullah.nurani.kdor

import io.github.saifullah.nurani.kdor.internal.NotificationQueue
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds

@OptIn(ExperimentalCoroutinesApi::class)
class NotificationQueueTest {

    /**
     * Ignores updates that come too fast, see NotificationUsageStats and RateEstimator in the source code of Android. The app
     * has already sent so many that Android does not tolerate more.
     */
    private class Android(private val currentMillis: () -> Long) {
        val shown = linkedMapOf<String, String>()
        val ignored = mutableListOf<String>()
        val history = mutableListOf<String>()
        private var averageMillis = 300.0
        private var lastMillis = currentMillis()

        fun notify(key: String, text: String) {
            val average = averageMillis * 0.8 + maxOf(0.5, (currentMillis() - lastMillis).toDouble()) * 0.2
            if (key in shown && 1000 / average > 5) {
                ignored += "$key: $text"
                return
            }
            averageMillis = average
            lastMillis = currentMillis()
            shown[key] = text
            history += "$key: $text"
        }
    }

    private fun test(block: suspend TestScope.(Android, NotificationQueue) -> Unit) = runTest {
        val android = Android { currentTime }
        block(android, NotificationQueue(backgroundScope, onError = { throw it }))
        assertEquals(emptyList(), android.ignored)
    }

    @Test
    fun losesNothingWhenEverythingHappensAtOnce() = test { android, queue ->
        val ids = List(20) { "$it" }
        for (step in listOf("Connecting", "Downloading", null)) {
            for (id in ids) queue.show(id, step) { android.notify(id, step ?: "Complete") }
            delay(1000.milliseconds)
        }
        delay(10_000.milliseconds)
        assertEquals(ids.associateWith { "Complete" }, android.shown)
    }

    @Test
    fun showsNewestProgress() = test { android, queue ->
        val ids = listOf("a", "b", "c")
        repeat(201) { step ->
            for (id in ids) queue.show(id, "Downloading") { android.notify(id, "$step") }
            delay(50.milliseconds)
        }
        delay(1000.milliseconds)
        assertEquals(ids.associateWith { "200" }, android.shown)
        // In these ten seconds, all of them had their turn again and again.
        for (id in ids) assertTrue(android.history.count { it.startsWith("$id:") } in 10..13, "$id: ${android.history}")
    }

    @Test
    fun importantThingsGoFirst() = test { android, queue ->
        val ids = listOf("a", "b", "c")
        for (id in ids) queue.show(id, "Downloading") { android.notify(id, "0") }
        delay(2000.milliseconds)
        android.history.clear()

        for (id in ids) queue.show(id, "Downloading") { android.notify(id, "1") }
        queue.show("d", null) { android.notify("d", "Complete") }
        queue.show("c", "Paused") { android.notify("c", "Paused") }
        assertEquals(listOf("a: 1"), android.history)
        delay(2000.milliseconds)
        assertEquals(listOf("a: 1", "c: Paused", "d: Complete", "b: 1"), android.history)
    }

    @Test
    fun forgetsWhatIsHidden() = test { android, queue ->
        repeat(10) { step -> queue.show("a", step) { android.notify("a", "$step") } }
        queue.hide("a") { android.shown -= "a" }
        delay(5000.milliseconds)
        assertEquals(emptyMap(), android.shown)
    }

    @Test
    fun tellsWhenNothingWaits() = test { android, queue ->
        var isEmpty = false
        queue.whenEmpty { isEmpty = true }
        assertTrue(isEmpty)

        isEmpty = false
        val ids = List(10) { "$it" }
        for (id in ids) queue.show(id, null) { android.notify(id, "Complete") }
        queue.whenEmpty { error("Only the last action counts") }
        queue.whenEmpty { isEmpty = true }
        delay(2650.milliseconds)
        assertEquals(9, android.shown.size)
        assertTrue(!isEmpty)
        delay(100.milliseconds)
        assertEquals(10, android.shown.size)
        assertTrue(isEmpty)

        // Hiding the last one that waits is enough.
        isEmpty = false
        queue.show("a", null) { android.notify("a", "Complete") }
        queue.whenEmpty { isEmpty = true }
        assertTrue(!isEmpty)
        queue.hide("a") {}
        assertTrue(isEmpty)
    }

    @Test
    fun goesOnAfterAnError() = runTest {
        val errors = mutableListOf<String?>()
        val queue = NotificationQueue(backgroundScope) { errors += it.message }
        val shown = mutableListOf<String>()
        queue.show("a", null) { error("Android is not in the mood") }
        queue.show("b", null) { shown += "b" }
        delay(1000.milliseconds)
        assertEquals(listOf<String?>("Android is not in the mood"), errors)
        assertEquals(listOf("b"), shown)
    }
}
