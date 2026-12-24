package io.github.saifullah.nurani.kdor

import io.github.saifullah.nurani.kdor.core.BackgroundExecution
import io.github.saifullah.nurani.kdor.core.Destination
import io.github.saifullah.nurani.kdor.core.Download
import io.github.saifullah.nurani.kdor.core.DownloadController
import io.github.saifullah.nurani.kdor.core.DownloadError
import io.github.saifullah.nurani.kdor.core.DownloadErrorCode
import io.github.saifullah.nurani.kdor.core.DownloadListener
import io.github.saifullah.nurani.kdor.core.DownloadNotifier
import io.github.saifullah.nurani.kdor.core.DownloadStatus.Cancelled
import io.github.saifullah.nurani.kdor.core.DownloadStatus.Completed
import io.github.saifullah.nurani.kdor.core.DownloadStatus.Downloading
import io.github.saifullah.nurani.kdor.core.DownloadStatus.Failed
import io.github.saifullah.nurani.kdor.core.DownloadStatus.Paused
import io.github.saifullah.nurani.kdor.core.DownloadStatus.Queued
import io.github.saifullah.nurani.kdor.core.DownloadStatus.WaitingForNetwork
import io.github.saifullah.nurani.kdor.core.KdorException
import io.github.saifullah.nurani.kdor.core.NetworkRequirement
import io.github.saifullah.nurani.kdor.core.NetworkStatus
import io.github.saifullah.nurani.kdor.core.RetryPolicy
import io.github.saifullah.nurani.kdor.core.store.DownloadRecord
import io.github.saifullah.nurani.kdor.core.store.DownloadStore
import io.github.saifullah.nurani.kdor.internal.KdorRegistry
import io.github.saifullah.nurani.kdor.testkit.RecordingBackground
import io.github.saifullah.nurani.kdor.testkit.RecordingNotifier
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** What stays when the app ends, and what the parts around Kdor get to know. */
class LifecycleTest : KdorTest() {

    // region The next start of the app

    @Test
    fun continuesAfterRestart() = test {
        listOf("a", "done", "paused").forEach(::add)
        finish("done")
        kdor.pause("paused")
        work()
        engine = FakeEngine()
        restart()
        assertStatus("a" to Downloading, "done" to Completed, "paused" to Paused)
        assertEquals(listOf(40L), engine.starts)
        assertEquals(40, kdor.find("paused")?.downloadedBytes)
        assertEquals(100, kdor.find("paused")?.totalBytes)
        assertComplete("done")
        finish("a")
        assertComplete("a")
        kdor.resume("paused")
        work()
        finish("paused")
        assertComplete("paused")
    }

    @Test
    fun continuesAfterCrash() = test {
        add("a")
        passTime(2_500)
        crash()
        assertEquals(listOf(40L), engine.starts)
        finish("a")
        assertComplete("a")
    }

    @Test
    fun continuesAfterCrashInFirstMoment() = test {
        kdor.enqueue("https://example.com/a.bin") { id = "a" }
        scope.testScheduler.runCurrent()
        crash()
        assertStatus("a" to Downloading)
        finish("a")
        assertComplete("a")
        assertEquals(setOf("/a.bin"), storage.addresses)
    }

    @Test
    fun startsAgainWhenPartIsGone() = test {
        add("a")
        kdor.close()
        work()
        storage.delete("test/a.part")
        engine = FakeEngine()
        start()
        assertEquals(listOf(0L), engine.starts)
        finish("a")
        assertComplete("a")
    }

    @Test
    fun keepsOrderAndRequests() = test({ settings = KdorSettings(maxConcurrentDownloads = 1) }) {
        repeat(5) { index ->
            add("$index") {
                tag = "tag $index"
                metadata["index"] = "$index"
                destination = Destination.AppFolder("folder $index")
            }
        }
        val before = kdor.downloads.value
        engine = FakeEngine()
        restart()
        val after = kdor.downloads.value
        assertEquals(before.map { it.id to it.createdAtMillis }, after.map { it.id to it.createdAtMillis })
        assertEquals("tag 3", after[3].request.tag)
        assertEquals(mapOf("index" to "3"), after[3].request.metadata)
        assertEquals(Destination.AppFolder("folder 3"), after[3].request.destination)
        // A new one comes last, also when the clock was turned back.
        assertTrue(add("new").state.value.createdAtMillis > after.last().createdAtMillis)
        assertEquals("new", kdor.downloads.value.last().id)
    }

    @Test
    fun keepsErrors() = test {
        add("a")
        fail("a", KdorException(DownloadError(DownloadErrorCode.HttpStatus, "Not there", httpStatus = 404)))
        engine = FakeEngine()
        restart()
        assertEquals(Failed, kdor.find("a")?.status)
        assertEquals(404, kdor.find("a")?.error?.httpStatus)
    }

    @Test
    fun doesNotContinueWhenAppDoesNotWantIt() = test {
        add("a")
        add("paused").pause()
        work()
        notifier = RecordingNotifier()
        engine = FakeEngine()
        restart { continueOnStart = false }
        assertStatus("a" to Paused, "paused" to Paused)
        assertEquals(emptyList(), engine.runs)
        // Its notification from the last time still says that it is running.
        assertEquals(listOf("a" to Paused), notifier.updates.value.map { it.id to it.status })
        kdor.resume("a")
        work()
        assertEquals(listOf(40L), engine.starts)
    }

    @Test
    fun waitsForOldInstance() = test {
        engine.onEnd = { withContext(NonCancellable) { delay(1000) } }
        add("a")
        kdor.close()
        engine = FakeEngine()
        start()
        val loaded = scope.async { kdor.awaitLoaded() }
        work()
        assertEquals(emptyList(), kdor.downloads.value)
        assertTrue(!loaded.isCompleted)
        passTime(1000)
        assertTrue(loaded.isCompleted)
        assertStatus("a" to Downloading)
        assertEquals(listOf(40L), engine.starts)
    }

    /** All instances share the work in the background. It must not end while one of them has not said what it needs. */
    @Test
    fun othersKnowThatItIsLoading() = test {
        val canLoad = CompletableDeferred<Unit>()
        val slowStore = object : DownloadStore {
            override suspend fun load(): List<DownloadRecord> = emptyList<DownloadRecord>().also { canLoad.await() }
            override suspend fun save(record: DownloadRecord) = Unit
            override suspend fun delete(id: String) = Unit
        }
        val calls = mutableListOf<String>()
        restart {
            store = slowStore
            background = object : BackgroundExecution {
                override fun start(active: List<Download>, network: NetworkRequirement) = Unit
                override fun stop() {
                    calls += if (KdorRegistry.isLoading) "too early" else "stop"
                }
            }
        }
        assertTrue(KdorRegistry.isLoading)
        assertEquals(emptyList(), calls)
        canLoad.complete(Unit)
        work()
        assertTrue(!KdorRegistry.isLoading)
        assertEquals(listOf("stop"), calls)
    }

    @Test
    fun removedStaysRemoved() = test {
        engine.onEnd = { withContext(NonCancellable) { delay(1000) } }
        add("a")
        kdor.remove("a")
        kdor.close()
        passTime(1000)
        assertEquals(emptySet(), storage.addresses)
        engine = FakeEngine()
        start()
        assertStatus()
    }

    @Test
    fun onlyOneWithTheSameName() = test {
        assertFailsWith<IllegalStateException> { start() }
        add("a")
        finish("a")
        assertComplete("a")
    }

    @Test
    fun doesNothingAfterClose() = test {
        add("a")
        val engine = engine
        kdor.close()
        kdor.close()
        work()
        assertTrue(engine.isClosed)
        assertFailsWith<IllegalStateException> { kdor.enqueue("https://example.com/b.bin") }
        kdor.pause("a")
        kdor.cancelAll()
        kdor.settings = KdorSettings()
        passTime(10_000)
        assertStatus("a" to Downloading)
        assertEquals(listOf("a"), engine.runs)
    }

    // endregion
    // region Bugs in the parts of an app

    private class BrokenStore : DownloadStore {
        override suspend fun load(): List<DownloadRecord> = error("load")
        override suspend fun save(record: DownloadRecord): Unit = error("save")
        override suspend fun delete(id: String): Unit = error("delete")
    }

    private class BrokenNotifier : DownloadNotifier {
        override fun attach(controller: DownloadController): Unit = error("attach")
        override fun update(download: Download): Unit = error("update")
        override fun remove(id: String): Unit = error("remove")
        override fun close(): Unit = error("close")
    }

    private class BrokenBackground : BackgroundExecution {
        override fun attach(controller: DownloadController): Unit = error("attach")
        override fun start(active: List<Download>, network: NetworkRequirement): Unit = error("start")
        override fun stop(): Unit = error("stop")
    }

    @Test
    fun downloadsAlthoughEverythingElseIsBroken() = test({
        store = BrokenStore()
        notifier = BrokenNotifier()
        background = BrokenBackground()
        retryPolicy = RetryPolicy { _, _ -> error("retry") }
        settings = KdorSettings(maxConcurrentDownloads = 1)
    }) {
        listOf("a", "b", "c", "d").forEach(::add)
        finish("a")
        assertComplete("a")
        fail("b")
        assertStatus("a" to Completed, "b" to Failed, "c" to Downloading, "d" to Queued)
        kdor.remove("c")
        work()
        finish("d")
        assertComplete("d")
    }

    @Test
    fun goesOnWhenFilesCannotBeDeleted() = test({ settings = KdorSettings(maxConcurrentDownloads = 1) }) {
        listOf("cancelled", "removed", "next").forEach(::add)
        kdor.pause("cancelled")
        work()
        assertStatus("cancelled" to Paused, "removed" to Downloading, "next" to Queued)
        storage.error = IllegalStateException("The permission is gone")
        kdor.cancel("cancelled")
        kdor.remove("removed")
        work()
        // The removed one has made room for the next one, which cannot write either.
        assertEquals(listOf("cancelled", "removed", "next"), engine.runs)
        assertStatus("cancelled" to Cancelled, "next" to Failed)
        engine = FakeEngine()
        restart()
        assertStatus("cancelled" to Cancelled, "next" to Failed)
    }

    // endregion
    // region What others get to know

    @Test
    fun tellsListeners() = test {
        val events = mutableListOf<String>()
        val listener = object : DownloadListener {
            override fun onChanged(download: Download) {
                if (events.lastOrNull() != "${download.id} ${download.status}") events += "${download.id} ${download.status}"
            }

            override fun onCompleted(download: Download) {
                events += "completed ${download.file}"
            }

            override fun onFailed(download: Download, error: DownloadError) {
                events += "failed ${error.code}"
            }

            override fun onRemoved(id: String) {
                events += "removed $id"
            }
        }
        kdor.addListener(listener)
        add("a")
        finish("a")
        add("b")
        fail("b", KdorException(DownloadErrorCode.Security, "No"))
        kdor.remove("b")
        work()
        val expected = """
            a Queued, a Connecting, a Downloading, a Finishing, a Completed, completed memory:/a.bin,
            b Queued, b Connecting, b Downloading, b Failed, failed Security, removed b
        """.split(',').map { it.trim() }
        assertEquals(expected, events)

        kdor.removeListener(listener)
        add("c")
        assertEquals(expected, events)
    }

    @Test
    fun observesOneDownload() = test {
        val seen = mutableListOf<String?>()
        val observer = scope.async { kdor.observe("a").collect { seen += it?.status?.name } }
        work()
        add("b")
        add("a")
        finish("b")
        finish("a")
        kdor.remove("a")
        work()
        observer.cancel()
        assertEquals(null, seen.first())
        assertEquals(listOf("Completed", null), seen.takeLast(2))
        assertEquals(1, seen.count { it == "Completed" })
    }

    @Test
    fun keepsAppAliveOnlyWhileNeeded() = test({ settings = KdorSettings(maxConcurrentDownloads = 1) }) {
        fun calls() = background.calls.value.fold(emptyList<List<String>>()) { all, call -> if (all.lastOrNull() == call) all else all + listOf(call) }
        // Something may be left from the last time.
        assertEquals(listOf(emptyList()), calls())
        add("a")
        add("b")
        val count = background.calls.value.size
        passTime(60_000)
        assertEquals(count, background.calls.value.size)
        finish("a")
        kdor.pause("b")
        work()
        assertEquals(listOf(emptyList(), listOf("a"), listOf("a", "b"), listOf("b"), emptyList()), calls())

        // Waiting for a network needs somebody who wakes the app up when there is one.
        network.status.value = NetworkStatus.Offline
        kdor.resume("b")
        work()
        assertStatus("a" to Completed, "b" to WaitingForNetwork)
        assertEquals(listOf("b"), background.calls.value.last())
    }

    @Test
    fun saysWhichNetworkIsNeeded() = test({ settings = KdorSettings(network = NetworkRequirement.Unmetered) }) {
        add("a")
        assertEquals(NetworkRequirement.Unmetered, background.networks.value.last())
        add("b") { network = NetworkRequirement.Any }
        assertEquals(NetworkRequirement.Any, background.networks.value.last())
        finish("b")
        assertEquals(NetworkRequirement.Unmetered, background.networks.value.last())
    }

    @Test
    fun updatesNotificationsAndProgress() = test {
        engine.firstBytes = { 40 }
        add("a")
        val first = assertNotNull(notifier.updates.value.lastOrNull())
        assertEquals(Downloading, first.status)
        passTime(500)
        val next = notifier.updates.value.last()
        assertEquals(40, next.downloadedBytes)
        assertEquals(100, next.totalBytes)
        assertEquals("a.bin", next.fileName)
        // Nothing arrives any more, so the speed goes down to zero and then nothing changes.
        passTime(10_000)
        assertEquals(0, kdor.find("a")?.bytesPerSecond)
        val count = notifier.updates.value.size
        passTime(10_000)
        assertEquals(count, notifier.updates.value.size)
        finish("a")
        assertEquals(Completed, notifier.updates.value.last().status)
        assertNull(notifier.updates.value.last().remainingMillis)
    }

    // endregion

    @Test
    fun restartKeepsPartsAlive() = test {
        // A new background and a new notifier are told about what is running.
        add("a")
        background = RecordingBackground()
        notifier = RecordingNotifier()
        engine = FakeEngine()
        restart()
        assertEquals(listOf("a"), background.calls.value.last())
        assertEquals(Downloading, notifier.updates.value.last().status)
    }
}
