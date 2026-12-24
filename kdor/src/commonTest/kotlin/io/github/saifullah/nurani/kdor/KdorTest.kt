package io.github.saifullah.nurani.kdor

import io.github.saifullah.nurani.kdor.core.DownloadErrorCode
import io.github.saifullah.nurani.kdor.core.DownloadRequest
import io.github.saifullah.nurani.kdor.core.DownloadStatus
import io.github.saifullah.nurani.kdor.core.KdorException
import io.github.saifullah.nurani.kdor.core.RetryPolicy
import io.github.saifullah.nurani.kdor.core.store.InMemoryDownloadStore
import io.github.saifullah.nurani.kdor.internal.DefaultKdor
import io.github.saifullah.nurani.kdor.testkit.FakeNetwork
import io.github.saifullah.nurani.kdor.testkit.MemoryStorage
import io.github.saifullah.nurani.kdor.testkit.RecordingBackground
import io.github.saifullah.nurani.kdor.testkit.RecordingNotifier
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestResult
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals

/** A Kdor with a [FakeEngine], in which time only passes when the test says so. */
@OptIn(ExperimentalCoroutinesApi::class)
abstract class KdorTest {

    protected class Environment(val scope: TestScope, private val configure: KdorConfig.() -> Unit) {
        var engine = FakeEngine()
        val storage = MemoryStorage()
        var store = InMemoryDownloadStore()
        var notifier = RecordingNotifier()
        var background = RecordingBackground()
        val network = FakeNetwork()
        lateinit var kdor: Kdor

        fun start(configureMore: KdorConfig.() -> Unit = {}) {
            val environment = this
            val config = KdorConfig().apply {
                name = "test"
                engine = environment.engine
                storage = environment.storage
                store = environment.store
                notifier = environment.notifier
                background = environment.background
                networkMonitor = environment.network
                retryPolicy = RetryPolicy { attempt, error ->
                    if (error.code == DownloadErrorCode.Network && attempt <= 2) attempt * 1000L else null
                }
                configure()
                configureMore()
            }
            val dispatcher = StandardTestDispatcher(scope.testScheduler)
            kdor = DefaultKdor(config, dispatcher, dispatcher, scope.testScheduler.timeSource) { scope.currentTime }
            work()
        }

        fun restart(configureMore: KdorConfig.() -> Unit = {}) {
            kdor.close()
            work()
            start(configureMore)
        }

        /** The app ends without a word. Only what was saved before is still there. */
        suspend fun crash() {
            val saved = store.load()
            kdor.close()
            work()
            store = InMemoryDownloadStore().also { new -> saved.forEach { new.save(it) } }
            engine = FakeEngine()
            start()
        }

        /** Lets everything run that does not have to wait. */
        fun work() = scope.runCurrent()

        fun passTime(millis: Long) {
            scope.advanceTimeBy(millis)
            work()
        }

        fun add(id: String, configure: DownloadRequest.Builder.() -> Unit = {}): DownloadTask {
            val task = kdor.enqueue("https://example.com/$id.bin") {
                this.id = id
                configure()
            }
            work()
            return task
        }

        fun finish(id: String) {
            engine.finish(id)
            work()
        }

        fun fail(id: String, error: Throwable = networkError()) {
            engine.fail(id, error)
            work()
        }

        fun status(id: String): DownloadStatus? = kdor.find(id)?.status

        fun assertStatus(vararg expected: Pair<String, DownloadStatus>) =
            assertEquals(expected.toMap(), kdor.downloads.value.associate { it.id to it.status })

        fun assertComplete(id: String) {
            val download = kdor.find(id)
            assertEquals(DownloadStatus.Completed, download?.status, download.toString())
            assertContentEquals(FakeEngine.CONTENT, storage.read(download!!.file!!.removePrefix("memory:")))
        }
    }

    protected fun test(configure: KdorConfig.() -> Unit = {}, block: suspend Environment.() -> Unit): TestResult = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        val environment = Environment(this, configure)
        environment.start()
        try {
            environment.block()
        } finally {
            environment.kdor.close()
            environment.work()
            Dispatchers.resetMain()
        }
    }

    protected companion object {
        fun networkError() = KdorException(DownloadErrorCode.Network, "The connection was lost")
    }
}
