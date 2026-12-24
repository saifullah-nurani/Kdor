package io.github.saifullah.nurani.kdor

import io.github.saifullah.nurani.kdor.core.DownloadStatus
import io.github.saifullah.nurani.kdor.testkit.EngineContractTest
import io.github.saifullah.nurani.kdor.testkit.ServedFile
import io.github.saifullah.nurani.kdor.testkit.serve
import io.github.saifullah.nurani.kdor.testkit.testBytes
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

/** On a computer, HttpURLConnection is another implementation than on Android. The device tests use the real one. */
class HttpUrlConnectionEngineTest : EngineContractTest() {
    override fun createEngine() = HttpUrlConnectionEngine()

    override val stopsAtOnce: Boolean get() = false

    /** Like looking up the address of a server on Android while the network changes. */
    @Test
    fun doesNotWaitForConnectionThatCannotBeBroken() {
        val end = CountDownLatch(1)
        val opened = AtomicInteger()
        val stuckEngine = object : HttpUrlConnectionEngine() {
            override fun openConnection(url: URL): HttpURLConnection {
                if (opened.incrementAndGet() > 1) return super.openConnection(url)
                end.await()
                throw IOException("Nobody waits for this any more")
            }
        }
        try {
            test({ engine = stuckEngine }) {
                val file = ServedFile(testBytes(10_000))
                val task = kdor.enqueue(server.serve("/a.bin", file))
                while (opened.get() == 0) delay(10.milliseconds)
                task.pause()
                task.state.first { it.status == DownloadStatus.Paused }
                task.resume()
                assertContentEquals(file.content, content(task.await()))
                assertEquals(2, opened.get())
            }
        } finally {
            end.countDown()
        }
    }
}
