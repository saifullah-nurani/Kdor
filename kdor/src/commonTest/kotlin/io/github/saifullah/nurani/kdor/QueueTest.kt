package io.github.saifullah.nurani.kdor

import io.github.saifullah.nurani.kdor.core.Download
import io.github.saifullah.nurani.kdor.core.DownloadError
import io.github.saifullah.nurani.kdor.core.DownloadErrorCode
import io.github.saifullah.nurani.kdor.core.DownloadPriority
import io.github.saifullah.nurani.kdor.core.DownloadStatus.Cancelled
import io.github.saifullah.nurani.kdor.core.DownloadStatus.Completed
import io.github.saifullah.nurani.kdor.core.DownloadStatus.Downloading
import io.github.saifullah.nurani.kdor.core.DownloadStatus.Failed
import io.github.saifullah.nurani.kdor.core.DownloadStatus.Paused
import io.github.saifullah.nurani.kdor.core.DownloadStatus.Queued
import io.github.saifullah.nurani.kdor.core.DownloadStatus.Retrying
import io.github.saifullah.nurani.kdor.core.DownloadStatus.WaitingForNetwork
import io.github.saifullah.nurani.kdor.core.KdorException
import io.github.saifullah.nurani.kdor.core.NetworkRequirement
import io.github.saifullah.nurani.kdor.core.NetworkStatus
import io.github.saifullah.nurani.kdor.core.RetryPolicy
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** What starts when, and what happens when somebody or something gets in the way. */
class QueueTest : KdorTest() {

    // region Order

    @Test
    fun startsOnlySoManyAtOnce() = test({ settings = KdorSettings(maxConcurrentDownloads = 2) }) {
        listOf("a", "b", "c").forEach(::add)
        assertStatus("a" to Downloading, "b" to Downloading, "c" to Queued)
        finish("a")
        assertStatus("a" to Completed, "b" to Downloading, "c" to Downloading)
        assertComplete("a")
    }

    @Test
    fun startsImportantFirst() = test({ settings = KdorSettings(maxConcurrentDownloads = 1) }) {
        add("first")
        add("low") { priority = DownloadPriority.Low }
        add("normal 1")
        add("normal 2")
        add("high") { priority = DownloadPriority.High }
        for (id in listOf("first", "high", "normal 1", "normal 2", "low")) finish(id)
        assertEquals(listOf("first", "high", "normal 1", "normal 2", "low"), engine.runs)
    }

    @Test
    fun orderCanBeReplaced() = test({
        settings = KdorSettings(maxConcurrentDownloads = 1)
        queueOrder = compareBy<Download> { it.displayName }
    }) {
        listOf("x", "c", "a", "b").forEach(::add)
        for (id in listOf("x", "a", "b", "c")) finish(id)
        assertEquals(listOf("x", "a", "b", "c"), engine.runs)
    }

    @Test
    fun moreCanStartWhenSettingChanges() = test({ settings = KdorSettings(maxConcurrentDownloads = 1) }) {
        listOf("a", "b", "c").forEach(::add)
        kdor.settings = kdor.settings.copy(maxConcurrentDownloads = 3)
        work()
        assertStatus("a" to Downloading, "b" to Downloading, "c" to Downloading)
        // Less does not stop what is running.
        kdor.settings = kdor.settings.copy(maxConcurrentDownloads = 1)
        add("d")
        finish("a")
        assertStatus("a" to Completed, "b" to Downloading, "c" to Downloading, "d" to Queued)
    }

    @Test
    fun engineOfSystemGetsEverythingAtOnce() = test({ settings = KdorSettings(maxConcurrentDownloads = 1) }) {
        kdor.close()
        work()
        engine = FakeEngine(runsOutsideApp = true)
        network.status.value = NetworkStatus.Offline
        start()
        listOf("a", "b", "c").forEach(::add)
        assertStatus("a" to Downloading, "b" to Downloading, "c" to Downloading)
    }

    // endregion
    // region Pause, resume, cancel, remove

    @Test
    fun continuesAfterPause() = test {
        add("a")
        kdor.pause("a")
        work()
        val paused = kdor.find("a")!!
        assertEquals(Paused, paused.status)
        assertEquals(40, paused.downloadedBytes)
        assertEquals(100, paused.totalBytes)
        kdor.pause("a")
        kdor.resume("a")
        work()
        assertStatus("a" to Downloading)
        finish("a")
        assertEquals(listOf("a", "a"), engine.runs)
        assertComplete("a")
        // Nothing happens to a complete download.
        kdor.pause("a")
        kdor.resume("a")
        kdor.cancel("a")
        work()
        assertStatus("a" to Completed)
    }

    @Test
    fun pauseMakesRoomForOthers() = test({ settings = KdorSettings(maxConcurrentDownloads = 1) }) {
        val a = add("a")
        add("b")
        a.pause()
        work()
        assertStatus("a" to Paused, "b" to Downloading)
        a.resume()
        work()
        assertStatus("a" to Queued, "b" to Downloading)
        a.pause()
        work()
        assertStatus("a" to Paused, "b" to Downloading)
    }

    @Test
    fun cancelDeletesPart() = test {
        add("a")
        assertEquals(setOf("test/a.part"), storage.addresses)
        kdor.cancel("a")
        work()
        assertStatus("a" to Cancelled)
        assertEquals(0, kdor.find("a")?.downloadedBytes)
        assertEquals(emptySet(), storage.addresses)
        assertEquals(listOf("a"), engine.discarded)

        kdor.resume("a")
        work()
        finish("a")
        assertComplete("a")
    }

    @Test
    fun cancelsWhatIsNotRunning() = test({ settings = KdorSettings(maxConcurrentDownloads = 1) }) {
        listOf("a", "b", "c").forEach(::add)
        kdor.pause("a")
        kdor.cancel("a")
        kdor.cancel("c")
        work()
        assertStatus("a" to Cancelled, "b" to Downloading, "c" to Cancelled)
        assertEquals(setOf("test/b.part"), storage.addresses)
    }

    @Test
    fun deletesFileOnlyWhenNobodyUsesIt() = test({ settings = KdorSettings(maxConcurrentDownloads = 1) }) {
        engine.onEnd = { withContext(NonCancellable) { delay(1000) } }
        add("a")
        add("b")
        add("c")
        kdor.cancel("a")
        work()
        // It says so at once, but the engine needs a moment.
        assertStatus("a" to Cancelled, "b" to Queued, "c" to Queued)
        assertEquals(setOf("test/a.part"), storage.addresses)
        passTime(1000)
        assertStatus("a" to Cancelled, "b" to Downloading, "c" to Queued)
        assertEquals(setOf("test/b.part"), storage.addresses)

        kdor.remove("b")
        work()
        assertStatus("a" to Cancelled, "c" to Queued)
        assertEquals(setOf("test/b.part"), storage.addresses)
        passTime(1000)
        assertStatus("a" to Cancelled, "c" to Downloading)
        assertEquals(setOf("test/c.part"), storage.addresses)
    }

    @Test
    fun canContinueWhileOldRunEnds() = test {
        engine.onEnd = { withContext(NonCancellable) { delay(1000) } }
        add("a")
        kdor.pause("a")
        kdor.resume("a")
        work()
        assertStatus("a" to Queued)
        assertEquals(listOf("a"), engine.runs)
        passTime(1000)
        assertStatus("a" to Downloading)
        finish("a")
        passTime(1000)
        assertComplete("a")
    }

    @Test
    fun removeKeepsCompleteFile() = test {
        add("a")
        add("b")
        finish("a")
        finish("b")
        kdor.remove("a")
        kdor.remove("b", deleteFile = true)
        work()
        assertStatus()
        assertEquals(setOf("/a.bin"), storage.addresses)
        assertEquals(emptyList(), store.load())
        assertEquals(listOf("a", "b"), notifier.removed.value)
    }

    @Test
    fun removeStopsDownload() = test {
        val task = add("a")
        kdor.remove("a")
        work()
        assertStatus()
        assertEquals(Cancelled, task.state.value.status)
        assertEquals(emptySet(), storage.addresses)
        assertEquals(emptyList(), store.load())
        // The same id is free again.
        add("a")
        finish("a")
        assertComplete("a")
    }

    @Test
    fun removesFinished() = test {
        listOf("done", "running", "cancelled", "failed", "paused").forEach { add(it) { connections = 1 } }
        kdor.settings = kdor.settings.copy(maxConcurrentDownloads = 9)
        work()
        finish("done")
        fail("failed", KdorException(DownloadErrorCode.HttpStatus, "404"))
        kdor.cancel("cancelled")
        kdor.pause("paused")
        work()
        kdor.removeFinished()
        work()
        assertStatus("running" to Downloading, "paused" to Paused)
        assertEquals(setOf("/done.bin", "test/running.part", "test/paused.part"), storage.addresses)
    }

    @Test
    fun worksOnGroups() = test({ settings = KdorSettings(maxConcurrentDownloads = 9) }) {
        add("a1") { tag = "a" }
        add("a2") { tag = "a" }
        add("b") { tag = "b" }
        add("none")
        kdor.pauseAll("a")
        work()
        assertStatus("a1" to Paused, "a2" to Paused, "b" to Downloading, "none" to Downloading)
        kdor.cancel("a2")
        kdor.pauseAll()
        work()
        assertStatus("a1" to Paused, "a2" to Cancelled, "b" to Paused, "none" to Paused)
        kdor.resumeAll("a")
        work()
        assertStatus("a1" to Downloading, "a2" to Cancelled, "b" to Paused, "none" to Paused)
        kdor.resumeAll()
        kdor.cancelAll("b")
        work()
        assertStatus("a1" to Downloading, "a2" to Cancelled, "b" to Cancelled, "none" to Downloading)
        kdor.cancelAll()
        work()
        assertTrue(kdor.downloads.value.all { it.status == Cancelled })
    }

    // endregion
    // region The same id again

    @Test
    fun sameIdIsSameDownload() = test {
        val first = add("a")
        val second = add("a")
        assertEquals(1, kdor.downloads.value.size)
        assertEquals(listOf("a"), engine.runs)
        finish("a")
        assertEquals(Completed, first.state.value.status)
        assertEquals(first.state.value, second.state.value)

        // It is there already.
        val third = add("a")
        assertEquals(Completed, third.state.value.status)
        assertEquals(listOf("a"), engine.runs)

        // The user has deleted the file.
        storage.delete("/a.bin")
        add("a")
        assertStatus("a" to Downloading)
        finish("a")
        assertComplete("a")
    }

    @Test
    fun sameIdBringsNewAddress() = test {
        add("a")
        fail("a", KdorException(DownloadError(DownloadErrorCode.HttpStatus, "The link has expired", httpStatus = 403)))
        assertStatus("a" to Failed)
        kdor.enqueue("https://example.com/new.bin") {
            id = "a"
            header("X-Token", "new")
        }
        work()
        assertEquals("https://example.com/new.bin", engine.requests.last().url)
        assertEquals("new", engine.requests.last().headers["X-Token"])
        // It goes on where it was.
        assertEquals(40, kdor.find("a")?.downloadedBytes)
        finish("a")
        assertComplete("a")
    }

    // endregion
    // region Errors

    @Test
    fun waitsAndTriesAgain() = test {
        val task = add("a")
        fail("a")
        val waiting = kdor.find("a")!!
        assertEquals(Retrying, waiting.status)
        assertEquals(1, waiting.attempt)
        assertEquals(DownloadErrorCode.Network, waiting.error?.code)
        passTime(999)
        assertStatus("a" to Retrying)
        passTime(1)
        assertStatus("a" to Downloading)
        assertNull(kdor.find("a")?.error)

        fail("a")
        assertEquals(2, kdor.find("a")?.attempt)
        passTime(1999)
        assertStatus("a" to Retrying)
        passTime(1)
        fail("a")
        val failed = kdor.find("a")!!
        assertEquals(Failed, failed.status)
        assertEquals(40, failed.downloadedBytes)
        assertEquals(DownloadErrorCode.Network, assertFailsWith<KdorException> { task.await() }.error.code)

        kdor.resume("a")
        work()
        finish("a")
        assertComplete("a")
    }

    @Test
    fun progressGivesNewAttempts() = test {
        engine.firstBytes = { run -> run * 5 }
        add("a")
        repeat(10) {
            fail("a")
            assertEquals(1, kdor.find("a")?.attempt)
            passTime(1000)
        }
        finish("a")
        assertComplete("a")
    }

    @Test
    fun startingOverIsNoProgress() = test {
        engine.acceptsRanges = false
        // Each time it starts from the beginning, and gets a little further or not.
        val bytes = listOf(40, 30, 35)
        engine.firstBytes = { run -> bytes[run - 1] }
        add("a")
        fail("a")
        passTime(1000)
        fail("a")
        assertEquals(2, kdor.find("a")?.attempt)
        passTime(2000)
        fail("a")
        assertStatus("a" to Failed)
    }

    @Test
    fun doesNotTryAgainWhenItIsNoUse() = test {
        add("a")
        fail("a", KdorException(DownloadErrorCode.HttpStatus, "404"))
        assertStatus("a" to Failed)
        passTime(100_000)
        assertEquals(listOf("a"), engine.runs)
    }

    @Test
    fun canBePausedWhileWaitingToTryAgain() = test {
        add("a")
        fail("a")
        kdor.pause("a")
        work()
        assertStatus("a" to Paused)
        assertNull(kdor.find("a")?.error)
        passTime(100_000)
        assertStatus("a" to Paused)
    }

    @Test
    fun othersGoOnWhileOneWaits() = test({
        settings = KdorSettings(maxConcurrentDownloads = 1)
        retryPolicy = RetryPolicy { _, _ -> 5000 }
    }) {
        add("a")
        add("b")
        fail("a")
        assertStatus("a" to Retrying, "b" to Downloading)
        passTime(5000)
        assertStatus("a" to Queued, "b" to Downloading)
        finish("b")
        assertStatus("a" to Downloading, "b" to Completed)
    }

    // endregion
    // region Network

    @Test
    fun waitsForNetwork() = test {
        network.status.value = NetworkStatus.Offline
        work()
        add("a")
        assertStatus("a" to WaitingForNetwork)
        assertEquals(emptyList(), engine.runs)
        network.status.value = NetworkStatus.Metered
        work()
        assertStatus("a" to Downloading)
    }

    @Test
    fun waitsForNetworkAfterItWasLost() = test {
        add("a")
        network.status.value = NetworkStatus.Offline
        work()
        // The connection may survive a short break.
        assertStatus("a" to Downloading)
        fail("a")
        assertStatus("a" to WaitingForNetwork)
        assertEquals(DownloadErrorCode.Network, kdor.find("a")?.error?.code)
        passTime(100_000)
        assertStatus("a" to WaitingForNetwork)
        network.status.value = NetworkStatus.Unmetered
        work()
        assertStatus("a" to Downloading)
        finish("a")
        assertComplete("a")
    }

    @Test
    fun waitsForNetworkWhenNothingArrivesAnyMore() = test {
        add("a")
        network.status.value = NetworkStatus.Offline
        passTime(2_000)
        assertStatus("a" to Downloading)
        passTime(2_000)
        assertStatus("a" to WaitingForNetwork)
        passTime(100_000)
        assertEquals(listOf("a"), engine.runs)
        network.status.value = NetworkStatus.Unmetered
        work()
        assertStatus("a" to Downloading)
        assertEquals(listOf(0L, 40L), engine.starts)
        finish("a")
        assertComplete("a")
    }

    /** The system has received more than it could give us because of the speed limit. */
    @Test
    fun waitsForNetworkAlthoughSomethingStillArrives() = test {
        add("a")
        network.status.value = NetworkStatus.Offline
        for (end in 41..44) {
            passTime(1_000)
            engine.receive("a", end)
        }
        assertStatus("a" to WaitingForNetwork)
        assertEquals(0, kdor.find("a")?.bytesPerSecond)
        network.status.value = NetworkStatus.Unmetered
        work()
        assertStatus("a" to Downloading)
        assertEquals(2, engine.starts.size)
        finish("a")
        assertComplete("a")
    }

    /** It would have to start from the beginning. */
    @Test
    fun getsWhatStillArrivesWhenServerCannotContinue() = test {
        engine.acceptsRanges = false
        add("a")
        network.status.value = NetworkStatus.Offline
        for (end in 41..44) {
            passTime(5_000)
            engine.receive("a", end)
        }
        assertStatus("a" to Downloading)
        passTime(11_000)
        assertStatus("a" to WaitingForNetwork)
    }

    @Test
    fun connectsAgainWhenNetworkChangeHasBrokenConnection() = test {
        add("a")
        assertEquals(0, engine.networkChanges)
        network.status.value = NetworkStatus.Offline
        passTime(2_000)
        assertEquals(1, engine.networkChanges)
        // Some bytes were still on their way.
        engine.receive("a", 50)
        network.status.value = NetworkStatus.Metered
        passTime(9_000)
        assertEquals(listOf("a"), engine.runs)
        passTime(3_000)
        assertStatus("a" to Downloading)
        assertEquals(listOf(0L, 50L), engine.starts)
        assertEquals(2, engine.networkChanges)
        assertEquals(0, kdor.find("a")?.attempt)
        // The new connection may be as slow as it likes.
        passTime(100_000)
        assertEquals(listOf("a", "a"), engine.runs)
        finish("a")
        assertComplete("a")
    }

    @Test
    fun keepsConnectionThatSurvivesNetworkChange() = test {
        add("a")
        network.status.value = NetworkStatus.Offline
        passTime(2_000)
        engine.receive("a", 44)
        network.status.value = NetworkStatus.Unmetered
        for (end in 45..48) {
            passTime(5_000)
            engine.receive("a", end)
        }
        passTime(100_000)
        assertStatus("a" to Downloading)
        assertEquals(listOf("a"), engine.runs)
        finish("a")
        assertComplete("a")
    }

    @Test
    fun usesOnlyAllowedNetwork() = test({ settings = KdorSettings(network = NetworkRequirement.Unmetered) }) {
        network.status.value = NetworkStatus.Metered
        work()
        add("a")
        add("anywhere") { network = NetworkRequirement.Any }
        assertStatus("a" to WaitingForNetwork, "anywhere" to Downloading)
        network.status.value = NetworkStatus.Unmetered
        work()
        assertStatus("a" to Downloading, "anywhere" to Downloading)
        // The user leaves the house.
        network.status.value = NetworkStatus.Metered
        work()
        assertStatus("a" to WaitingForNetwork, "anywhere" to Downloading)
        assertEquals(40, kdor.find("a")?.downloadedBytes)
        // The user allows mobile data.
        kdor.settings = kdor.settings.copy(network = NetworkRequirement.Any)
        work()
        assertStatus("a" to Downloading, "anywhere" to Downloading)
        finish("a")
        assertComplete("a")
    }

    @Test
    fun doesNotStartWithoutNetworkAfterPause() = test {
        add("a")
        kdor.pause("a")
        network.status.value = NetworkStatus.Offline
        work()
        assertStatus("a" to Paused)
        kdor.resume("a")
        work()
        assertStatus("a" to WaitingForNetwork)
        kdor.pause("a")
        network.status.value = NetworkStatus.Unmetered
        work()
        assertStatus("a" to Paused)
    }

    // endregion

    @Test
    fun awaitReturnsOrThrows() = test {
        val done = add("done")
        val cancelled = add("cancelled")
        val waiting = scope.async { runCatching { cancelled.await() } }
        finish("done")
        assertEquals("memory:/done.bin", done.await().file)
        cancelled.cancel()
        assertEquals(DownloadErrorCode.Cancelled, (waiting.await().exceptionOrNull() as KdorException).error.code)

        val open = add("open")
        val endless = scope.async { runCatching { open.await() } }
        work()
        kdor.close()
        assertEquals(DownloadErrorCode.Cancelled, (endless.await().exceptionOrNull() as KdorException).error.code)
        // It is not cancelled at all, it goes on the next time.
        assertEquals(Downloading, open.state.value.status)
    }
}
