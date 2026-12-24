package io.github.saifullah.nurani.kdor

import io.github.saifullah.nurani.kdor.core.Download
import io.github.saifullah.nurani.kdor.core.DownloadError
import io.github.saifullah.nurani.kdor.core.DownloadErrorCode
import io.github.saifullah.nurani.kdor.core.DownloadRequest
import io.github.saifullah.nurani.kdor.core.DownloadStatus
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.TestTimeSource

class NotificationsTest {

    private class Recorder(time: TestTimeSource, private val before: Set<String> = emptySet()) : AbstractDownloadNotifier(NotificationTexts(), time) {
        val events = mutableListOf<String>()

        fun take() = events.toList().also { events.clear() }

        override fun shownBefore() = before
        override fun showProgress(download: Download) = add("progress ${download.id} ${download.status} ${download.downloadedBytes}")
        override fun showCompleted(download: Download) = add("completed ${download.id}")
        override fun showFailed(download: Download) = add("failed ${download.id}")
        override fun dismiss(id: String) = add("dismiss $id")

        private fun add(event: String) {
            events += event
        }
    }

    private val time = TestTimeSource()

    private fun download(status: DownloadStatus, bytes: Long = 0, id: String = "a", configure: DownloadRequest.Builder.() -> Unit = {}) =
        Download(id, DownloadRequest("https://example.com/$id.bin", configure), status, downloadedBytes = bytes, totalBytes = 100)

    @Test
    fun sortsChanges() {
        val notifier = Recorder(time)
        for (status in listOf(DownloadStatus.Connecting, DownloadStatus.Downloading, DownloadStatus.Finishing, DownloadStatus.Completed)) {
            notifier.update(download(status))
        }
        assertEquals(listOf("progress a Connecting 0", "progress a Downloading 0", "progress a Finishing 0", "completed a"), notifier.take())
        notifier.update(download(DownloadStatus.Failed))
        notifier.update(download(DownloadStatus.Cancelled))
        notifier.remove("a")
        assertEquals(listOf("failed a", "dismiss a", "dismiss a"), notifier.take())
    }

    @Test
    fun leavesOutProgressThatComesTooFast() {
        val notifier = Recorder(time)
        repeat(41) {
            notifier.update(download(DownloadStatus.Downloading, bytes = it.toLong()))
            time += 100.milliseconds
        }
        assertEquals(listOf(0, 10, 20, 30, 40).map { "progress a Downloading $it" }, notifier.take())
        // Something important never waits.
        notifier.update(download(DownloadStatus.Paused, 41))
        notifier.update(download(DownloadStatus.Queued, 41))
        assertEquals(listOf("progress a Paused 41", "progress a Queued 41"), notifier.take())
    }

    @Test
    fun doesNotShowWhatHasNotStarted() {
        val notifier = Recorder(time)
        val waiting = listOf(DownloadStatus.Queued, DownloadStatus.WaitingForNetwork, DownloadStatus.Paused)
        waiting.forEach { notifier.update(download(it)) }
        assertEquals(emptyList(), notifier.take())
        notifier.update(download(DownloadStatus.Connecting))
        waiting.forEach { notifier.update(download(it)) }
        val expected = listOf("progress a Connecting 0", "progress a Queued 0", "progress a WaitingForNetwork 0", "progress a Paused 0")
        assertEquals(expected, notifier.take())
    }

    @Test
    fun updatesWhatIsLeftFromLastTime() {
        val notifier = Recorder(time, before = setOf("a"))
        notifier.attach(NoController)
        notifier.update(download(DownloadStatus.Queued))
        notifier.update(download(DownloadStatus.Queued, id = "b"))
        assertEquals(listOf("progress a Queued 0"), notifier.take())
    }

    @Test
    fun respectsWishForSilence() {
        val notifier = Recorder(time)
        for (status in DownloadStatus.entries) notifier.update(download(status) { showNotification = false })
        assertEquals(emptyList(), notifier.take())
    }

    @Test
    fun saysWhatHappens() {
        val texts = NotificationTexts()
        val running = download(DownloadStatus.Downloading, 2_400_000).copy(totalBytes = 12_000_000, bytesPerSecond = 120_000)
        assertEquals("2.4 MB of 12 MB · 120 kB/s · 1 min left", texts.text(running))
        assertEquals("2.4 MB", texts.text(running.copy(totalBytes = null, bytesPerSecond = 0)))
        assertEquals("Paused · 2.4 MB of 12 MB", texts.text(running.copy(status = DownloadStatus.Paused)))
        assertEquals("Download complete · 999 B", texts.text(running.copy(status = DownloadStatus.Completed, downloadedBytes = 999)))
        val error = DownloadError(DownloadErrorCode.HttpStatus, "", httpStatus = 404)
        assertEquals("Download failed · the file does not exist", texts.text(running.copy(status = DownloadStatus.Failed, error = error)))
        assertEquals("a.bin", texts.title(running))
        val summaries = List(3) { count -> texts.summary(List(count) { running }) }
        assertEquals(listOf("Downloading", "Downloading 1 file", "Downloading 2 files"), summaries)
        val waiting = running.copy(status = DownloadStatus.WaitingForNetwork)
        assertEquals("Downloading 1 file", texts.summary(listOf(waiting, running)))
        assertEquals("Waiting for a network", texts.summary(listOf(waiting, waiting)))
        for (status in DownloadStatus.entries) assertEquals(false, texts.text(download(status)).isBlank(), status.name)
    }

    @Test
    fun namesGroups() {
        val texts = NotificationTexts()
        fun title(vararg statuses: DownloadStatus) = texts.groupTitle("any", statuses.map { download(it) })
        assertEquals("Finished downloads", title(DownloadStatus.Completed, DownloadStatus.Failed))
        assertEquals("Downloads", title(DownloadStatus.Completed, DownloadStatus.Paused))
        assertEquals("Downloading 1 file", title(DownloadStatus.Completed, DownloadStatus.Paused, DownloadStatus.Downloading))
    }

    @Test
    fun onlyWorkIsInGroupOfWork() {
        val working = DownloadStatus.entries.filter { NotificationGroup.of(download(it)) == NotificationGroup.RUNNING }
        val expected = listOf(
            DownloadStatus.Queued, DownloadStatus.Connecting, DownloadStatus.Downloading, DownloadStatus.Retrying, DownloadStatus.Finishing,
        )
        assertEquals(expected.toSet(), working.toSet())
    }

    @Test
    fun writesSizesAndTimes() {
        val texts = object : NotificationTexts() {
            fun sizeOf(bytes: Long) = size(bytes)
            fun timeOf(millis: Long) = duration(millis)
        }
        val sizes = listOf(
            0L to "0 B", 999L to "999 B", 1000L to "1 kB", 1449L to "1.4 kB", 99_900L to "99.9 kB", 123_456L to "123 kB",
            999_949L to "1000 kB", 999_960L to "1 MB", 1_000_000L to "1 MB", 5_368_709_120L to "5.4 GB", 5_000_000_000_000_000 to "5000 TB",
        )
        for ((bytes, text) in sizes) assertEquals(text, texts.sizeOf(bytes), "$bytes")
        val times = listOf(1L to "1 s", 59_000L to "59 s", 60_000L to "1 min", 89_000L to "1 min", 90_000L to "2 min", 5_400_000L to "1 h 30 min")
        for ((millis, text) in times) assertEquals(text, texts.timeOf(millis), "$millis")
    }
}
