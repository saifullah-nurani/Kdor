package io.github.saifullah.nurani.kdor

import android.Manifest
import android.app.Activity
import android.app.ActivityManager
import android.app.Notification
import android.app.NotificationManager
import android.app.job.JobInfo
import android.app.job.JobScheduler
import android.content.Intent
import android.graphics.Color
import android.os.Build
import android.service.notification.StatusBarNotification
import androidx.core.app.NotificationCompat
import androidx.test.platform.app.InstrumentationRegistry
import io.github.saifullah.nurani.kdor.core.BackgroundExecution
import io.github.saifullah.nurani.kdor.core.Download
import io.github.saifullah.nurani.kdor.core.DownloadNotifier
import io.github.saifullah.nurani.kdor.core.DownloadStatus
import io.github.saifullah.nurani.kdor.core.NetworkMonitor
import io.github.saifullah.nurani.kdor.core.NetworkStatus
import io.github.saifullah.nurani.kdor.core.RetryPolicy
import io.github.saifullah.nurani.kdor.core.store.InMemoryDownloadStore
import io.github.saifullah.nurani.kdor.internal.BackgroundWork
import io.github.saifullah.nurani.kdor.internal.KdorForegroundService
import io.github.saifullah.nurani.kdor.internal.Notifications
import io.github.saifullah.nurani.kdor.testkit.FakeNetwork
import io.github.saifullah.nurani.kdor.testkit.MemoryStorage
import io.github.saifullah.nurani.kdor.testkit.ServedFile
import io.github.saifullah.nurani.kdor.testkit.TestServer
import io.github.saifullah.nurani.kdor.testkit.serve
import io.github.saifullah.nurani.kdor.testkit.testBytes
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.TestResult
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

/** An empty screen, for what Android only allows while the user sees the app. */
class TestActivity : Activity()

private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
private val manager get() = context.getSystemService(NotificationManager::class.java)
private val scheduler get() = context.getSystemService(JobScheduler::class.java)

private class Environment(val server: TestServer, val kdor: Kdor) {
    /** A file of 4 MB. It comes in four parts at the same time, each with 60 pieces. */
    fun slowFile(path: String, seconds: Int = 6): String =
        server.serve(path, ServedFile(testBytes(4_000_000), beforePiece = { delay(seconds.seconds / 60) }))
}

private fun test(
    notifier: DownloadNotifier,
    background: BackgroundExecution = BackgroundExecution.None,
    network: NetworkMonitor = SystemNetworkMonitor(),
    block: suspend Environment.() -> Unit,
): TestResult = runTest(timeout = 2.minutes) {
    withContext(Dispatchers.Default) {
        allowNotifications()
        do {
            // Some of the last test may still wait for their turn.
            manager.cancelAll()
            delay(500.milliseconds)
        } while (allShown().isNotEmpty() || manager.activeNotifications.any { it.id == Notifications.TITLE_ID })
        val server = TestServer.start()
        val kdor = Kdor {
            name = "notifications"
            storage = MemoryStorage()
            store = InMemoryDownloadStore()
            this.notifier = notifier
            this.background = background
            networkMonitor = network
            retryPolicy = RetryPolicy.Never
        }
        try {
            Environment(server, kdor).block()
        } finally {
            kdor.cancelAll()
            kdor.downloads.first { all -> all.none { it.status.isActive } }
            kdor.close()
            server.close()
        }
    }
}

private fun openApp(): Activity =
    instrumentation.startActivitySync(Intent(context, TestActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))

private suspend fun allowNotifications() {
    if (Build.VERSION.SDK_INT < 33 || manager.areNotificationsEnabled()) return
    try {
        instrumentation.uiAutomation.grantRuntimePermission(context.packageName, Manifest.permission.POST_NOTIFICATIONS)
    } catch (_: SecurityException) {
        // Some phones, for example from OPPO, only let the person in front of them do this.
        val activity = openApp()
        instrumentation.runOnMainSync { activity.requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1) }
        val isAllowed = withTimeoutOrNull(1.minutes) {
            while (!manager.areNotificationsEnabled()) delay(200.milliseconds)
            true
        }
        instrumentation.runOnMainSync { activity.finish() }
        assertNotNull(isAllowed, "This phone does not let a test allow notifications. Tap on \"Allow\" when it asks")
    }
}

private suspend fun eventually(what: String, limit: Duration = 15.seconds, isTrue: suspend () -> Boolean) {
    val result = withTimeoutOrNull(limit) {
        while (!isTrue()) delay(50.milliseconds)
        true
    }
    assertNotNull(result, "Not after $limit: $what. Notifications: ${manager.activeNotifications.map { it.describe() }}")
}

private val StatusBarNotification.title get() = notification.extras.getCharSequence(Notification.EXTRA_TITLE).toString()
private val StatusBarNotification.text get() = notification.extras.getCharSequence(Notification.EXTRA_TEXT).toString()
private val StatusBarNotification.buttons get() = notification.actions.orEmpty().map { it.title.toString() }
private fun StatusBarNotification.describe() = "$tag: $title, $text, $buttons"

/** Those of single downloads. When there are several, Android can add one of its own for all of them. */
private fun allShown() = manager.activeNotifications.filter { it.id == Notifications.ID && it.tag.orEmpty().startsWith("notifications/") }

/** The titles of groups with the texts of what is in them. Without a title, Android shows everything on its own. */
private fun groups(): Map<String, Set<String>> {
    val members = allShown().groupBy { it.notification.group }
    return manager.activeNotifications.filter { it.id == Notifications.TITLE_ID }.associate { title ->
        assertNotEquals(0, title.notification.flags and Notification.FLAG_GROUP_SUMMARY)
        title.title to members[title.notification.group].orEmpty().map { it.title }.toSet()
    }
}

private fun shown(): StatusBarNotification? = allShown().let { if (it.isEmpty()) null else it.single() }

private fun press(button: String) = shown()!!.notification.actions.single { it.title == button }.actionIntent.send()

class AndroidNotifierTest {

    @Test
    fun followsDownloadAndItsButtonsWork() = test(SystemDownloadNotifier()) {
        val task = kdor.enqueue(slowFile("/film.mp4")) { title = "The film" }
        eventually("Progress") { shown()?.text?.contains(" of 4 MB") == true }
        with(shown()!!) {
            assertEquals("The film", title)
            assertEquals(listOf("Pause", "Cancel"), buttons)
            assertEquals(Notifications.PROGRESS_CHANNEL, notification.channelIdOrNull ?: Notifications.PROGRESS_CHANNEL)
            assertEquals(Build.VERSION.SDK_INT < 34, isOngoing)
            assertEquals(100, notification.extras.getInt(Notification.EXTRA_PROGRESS_MAX))
            assertTrue(notification.extras.getInt(Notification.EXTRA_PROGRESS) in 1..99)
        }

        press("Pause")
        eventually("Paused") { shown()?.text?.startsWith("Paused · ") == true }
        assertEquals(DownloadStatus.Paused, task.state.value.status)
        assertEquals(listOf("Resume", "Cancel"), shown()!!.buttons)
        assertTrue(!shown()!!.isOngoing)

        press("Resume")
        assertEquals(DownloadStatus.Completed, task.await().status)
        eventually("Complete") { shown()?.text == "Download complete · 4 MB" }
        with(shown()!!) {
            assertEquals(emptyList(), buttons)
            assertEquals(Notifications.RESULT_CHANNEL, notification.channelIdOrNull ?: Notifications.RESULT_CHANNEL)
            assertNotEquals(0, notification.flags and Notification.FLAG_AUTO_CANCEL)
            assertTrue(!isOngoing)
        }

        task.remove()
        eventually("Nothing") { shown() == null }
    }

    @Test
    fun cancelButtonTakesNotificationAway() = test(SystemDownloadNotifier()) {
        val task = kdor.enqueue(slowFile("/film.mp4"))
        eventually("Progress") { shown() != null }
        press("Cancel")
        eventually("Nothing") { shown() == null }
        assertEquals(DownloadStatus.Cancelled, task.state.value.status)
    }

    @Test
    fun failedDownloadCanBeTriedAgain() = test(SystemDownloadNotifier()) {
        val task = kdor.enqueue("${server.url}/report.pdf")
        eventually("Failed") { shown()?.text == "Download failed · the file does not exist" }
        server.serve("/report.pdf", ServedFile(testBytes(1500)))
        press("Try again")
        eventually("Complete") { shown()?.text == "Download complete · 1.5 kB" }
        assertEquals(DownloadStatus.Completed, task.state.value.status)
    }

    @Test
    fun staysAwayWhenUserDoesNotWantToSeeProgress() = test(SystemDownloadNotifier()) {
        val task = kdor.enqueue(slowFile("/film.mp4", seconds = 20))
        eventually("Progress") { shown()?.text?.contains(" of 4 MB") == true }
        delay(3.seconds)
        assertNotNull(shown())
        manager.cancel(shown()!!.tag, Notifications.ID)
        delay(3.seconds)
        assertEquals(null, shown()?.describe())
        assertEquals(DownloadStatus.Downloading, task.state.value.status)
        task.pause()
        eventually("Something new") { shown()?.text?.startsWith("Paused · ") == true }
    }

    /** Android ignores updates that come too fast. */
    @Test
    fun showsEveryResultWhenAllEndAtOnce() = test(SystemDownloadNotifier()) {
        kdor.settings = KdorSettings(maxConcurrentDownloads = 10)
        repeat(2) { round ->
            val tasks = List(10) { kdor.enqueue(slowFile("/$round-$it.bin", seconds = 5)) }
            tasks.forEach { assertEquals(DownloadStatus.Completed, it.await().status) }
            eventually("Complete") { allShown().count { it.title.startsWith("$round-") && it.text == "Download complete · 4 MB" } == 10 }
        }
    }

    /** Android refuses new notifications when an app already has 50, or 25 on Android 10 and 11. */
    @Test
    fun keepsRoomForNewNotifications() = test(SystemDownloadNotifier()) {
        val tasks = List(55) { number ->
            server.serve("/$number.bin", ServedFile(testBytes(1500)))
            kdor.enqueue("${server.url}/$number.bin")
        }
        tasks.forEach { assertEquals(DownloadStatus.Completed, it.await().status) }
        eventually("The last one", 30.seconds) { allShown().any { it.title == "54.bin" && it.text.startsWith("Download complete") } }
        assertTrue(allShown().size in 10..35, "${allShown().size}")
    }

    @Test
    fun putsResultsInGroup() = test(SystemDownloadNotifier()) {
        val a = kdor.enqueue(slowFile("/a.bin", seconds = 1))
        a.await()
        eventually("One result") { shown()?.text == "Download complete · 4 MB" }
        delay(1.seconds)
        assertEquals(emptyMap(), groups(), "A single one needs no title")

        val b = kdor.enqueue("${server.url}/b.bin")
        eventually("Both") { groups() == mapOf("Finished downloads" to setOf("a.bin", "b.bin")) }

        val c = kdor.enqueue(slowFile("/c.bin", seconds = 20))
        eventually("Progress") { allShown().size == 3 }
        c.pause()
        eventually("Paused, too") { groups() == mapOf("Downloads" to setOf("a.bin", "b.bin", "c.bin")) }
        c.resume()
        eventually("It runs, so it leaves") { groups() == mapOf("Finished downloads" to setOf("a.bin", "b.bin")) && allShown().size == 3 }
        c.remove()

        a.remove()
        eventually("Only one") { allShown().size == 1 }
        assertEquals(setOf("b.bin"), groups().values.singleOrNull())
        b.remove()
        eventually("Nothing") { manager.activeNotifications.none { it.id == Notifications.ID || it.id == Notifications.TITLE_ID } }
    }

    @Test
    fun appDecidesAboutGroups() {
        val notifier = object : SystemDownloadNotifier() {
            override fun group(download: Download) = download.request.tag
            override fun customizeTitle(builder: NotificationCompat.Builder, group: String, downloads: List<Download>) {
                builder.setContentTitle("$group: ${downloads.count { it.status == DownloadStatus.Completed }} of ${downloads.size}")
            }
        }
        test(notifier) {
            kdor.settings = KdorSettings(maxConcurrentDownloads = 10)
            kdor.enqueue(slowFile("/alone.mp4", seconds = 12))
            for (season in 1..2) {
                kdor.enqueue(slowFile("/$season-1.mp4", seconds = 5)) { tag = "Season $season" }
                kdor.enqueue(slowFile("/$season-2.mp4", seconds = 12)) { tag = "Season $season" }
            }
            fun seasons(complete: Int) = (1..2).associate { "Season $it: $complete of 2" to setOf("$it-1.mp4", "$it-2.mp4") }
            eventually("Both seasons") { groups() == seasons(complete = 0) }
            assertEquals(null, allShown().single { it.title == "alone.mp4" }.notification.group)
            eventually("The first episodes") { groups() == seasons(complete = 1) }
            eventually("All episodes") { groups() == seasons(complete = 2) }
        }
    }

    /** Each Kdor has its own titles, and they must not take away the notifications of another one. */
    @Test
    fun groupsOfTwoKdorsAreSeparate() = test(SystemDownloadNotifier()) {
        val other = Kdor {
            name = "other"
            storage = MemoryStorage()
            store = InMemoryDownloadStore()
            background = BackgroundExecution.None
        }
        try {
            server.serve("/small.bin", ServedFile(testBytes(1500)))
            val mine = List(2) { kdor.enqueue("${server.url}/small.bin") { title = "mine $it" } }
            val others = List(2) { other.enqueue("${server.url}/small.bin") { title = "other $it" } }
            fun titles() = manager.activeNotifications.count { it.id == Notifications.TITLE_ID }
            eventually("Two groups") { titles() == 2 && mine.plus(others).all { it.state.value.status == DownloadStatus.Completed } }
            others.forEach { it.remove() }
            eventually("Only my group") { titles() == 1 }
            delay(1.seconds)
            assertEquals(mapOf("Finished downloads" to setOf("mine 0", "mine 1")), groups())
        } finally {
            other.close()
        }
    }

    @Test
    fun canBeCustomized() {
        val notifier = object : SystemDownloadNotifier(GermanTexts) {
            override fun customize(builder: NotificationCompat.Builder, download: Download) {
                builder.setColor(Color.RED).setSubText(download.request.tag)
            }
        }
        test(notifier) {
            kdor.enqueue(slowFile("/secret.mp4")) { showNotification = false }
            kdor.enqueue(slowFile("/film.mp4")) { tag = "Staffel 1" }
            eventually("Progress") { shown() != null }
            assertEquals(listOf("Anhalten", "Abbrechen"), shown()!!.buttons)
            assertEquals(Color.RED, shown()!!.notification.color)
            assertEquals("Staffel 1", shown()!!.notification.extras.getCharSequence(Notification.EXTRA_SUB_TEXT))
        }
    }

    private object GermanTexts : NotificationTexts() {
        override val pause = "Anhalten"
        override val cancel = "Abbrechen"
    }

    private val Notification.channelIdOrNull get() = if (Build.VERSION.SDK_INT >= 26) channelId else null
}

class AndroidBackgroundTest {

    /** The title of the group. Android wants to see it while the app works in the background. */
    private fun summary() = manager.activeNotifications.singleOrNull { it.tag == null && it.id == Notifications.ID }

    private fun job(id: Int = BackgroundWork.JOB_ID): JobInfo? = scheduler.allPendingJobs.singleOrNull { it.id == id }

    private fun isNothingLeft() = summary() == null && scheduler.allPendingJobs.isEmpty() && !isServiceRunning()

    @Suppress("DEPRECATION") // It still tells an app about its own services.
    private fun isServiceRunning() = context.getSystemService(ActivityManager::class.java).getRunningServices(100)
        .any { it.service.className == KdorForegroundService::class.java.name && it.foreground }

    /** Like in an app without the permission for the service. */
    private object OnlyJob : SystemBackgroundExecution() {
        override val usesForegroundService: Boolean get() = false
    }

    /** What Android allows when the user has started the download. */
    private fun hasBestWork(withService: Boolean = true) = summary() != null && job(BackgroundWork.SECOND_JOB_ID) != null && when {
        Build.VERSION.SDK_INT >= 34 -> job()?.isUserInitiated == true && isServiceRunning() == withService
        else -> isServiceRunning() && job() == null
    }

    @Test
    fun runsWhileSomethingIsDownloaded() = runsWhileSomethingIsDownloaded(SystemBackgroundExecution(), withService = true)

    @Test
    fun runsWithoutServiceWhileSomethingIsDownloaded() {
        if (Build.VERSION.SDK_INT >= 34) runsWhileSomethingIsDownloaded(OnlyJob, withService = false)
    }

    private fun runsWhileSomethingIsDownloaded(background: BackgroundExecution, withService: Boolean) = test(SystemDownloadNotifier(), background) {
        val activity = openApp()
        try {
            val tasks = listOf("/a.bin", "/b.bin").map { kdor.enqueue(slowFile(it)) }
            eventually("Work in the background") { hasBestWork(withService) }
            eventually("Both files") { summary()?.title == "Downloading 2 files" }

            tasks[0].pause()
            eventually("One less") { summary()?.title == "Downloading 1 file" }
            tasks[1].await()
            eventually("Nothing left to do") { isNothingLeft() }
            // The notifications of the downloads themselves stay.
            eventually("Results") { allShown().map { it.text.substringBefore(" · ") }.toSet() == setOf("Paused", "Download complete") }
        } finally {
            instrumentation.runOnMainSync { activity.finish() }
        }
    }

    private fun stopFirstJob() = shell("cmd jobscheduler timeout -u 0 ${context.packageName} ${BackgroundWork.JOB_ID}")

    /** Android takes away the notifications together with the job. They must not look like something the user has swiped away. */
    @Test
    fun progressComesBackAfterAndroidHasStoppedJob() {
        if (Build.VERSION.SDK_INT < 34) return
        test(SystemDownloadNotifier(), OnlyJob) {
            val activity = openApp()
            try {
                val tasks = listOf("/a.bin", "/b.bin").map { kdor.enqueue(slowFile(it, seconds = 25)) }
                eventually("Progress") { hasBestWork(withService = false) && allShown().count { " of 4 MB" in it.text } == 2 }
                delay(3.seconds)
                stopFirstJob()
                delay(6.seconds)
                assertEquals(2, allShown().count { " of 4 MB" in it.text }, "${allShown().map { it.describe() }}")
                tasks.forEach { assertEquals(DownloadStatus.Completed, it.await().status) }
                eventually("Nothing left to do") { isNothingLeft() }
            } finally {
                instrumentation.runOnMainSync { activity.finish() }
            }
        }
    }

    @Test
    fun serviceGoesOnWhenAndroidStopsJob() {
        if (Build.VERSION.SDK_INT < 34) return
        test(SystemDownloadNotifier(), SystemBackgroundExecution()) {
            val activity = openApp()
            try {
                val tasks = listOf("/a.bin", "/b.bin").map { kdor.enqueue(slowFile(it, seconds = 20)) }
                eventually("Progress") { hasBestWork() && allShown().count { " of 4 MB" in it.text } == 2 }
                delay(3.seconds)
                stopFirstJob()
                repeat(20) {
                    delay(200.milliseconds)
                    assertTrue(isServiceRunning() && summary() != null, "The service has lost its notification")
                    assertEquals(2, allShown().size)
                }
                tasks.forEach { assertEquals(DownloadStatus.Completed, it.await().status) }
                eventually("Nothing left to do") { isNothingLeft() }
            } finally {
                instrumentation.runOnMainSync { activity.finish() }
            }
        }
    }

    /** In the background, Android would not let it start again when the network is back. */
    @Test
    fun serviceWaitsForNetwork() {
        if (Build.VERSION.SDK_INT < 34) return
        val network = FakeNetwork()
        test(SystemDownloadNotifier(), SystemBackgroundExecution(), network) {
            val activity = openApp()
            try {
                val task = kdor.enqueue(slowFile("/a.bin", seconds = 15))
                eventually("Work in the background") { hasBestWork() && task.state.value.downloadedBytes > 0 }
                network.status.value = NetworkStatus.Offline
                eventually("Waiting") { task.state.value.status == DownloadStatus.WaitingForNetwork }
                eventually("It says so") { summary()?.title == "Waiting for a network" }
                delay(3.seconds)
                assertTrue(isServiceRunning(), "The service has ended")

                network.status.value = NetworkStatus.Unmetered
                assertEquals(DownloadStatus.Completed, task.await().status)
                eventually("Nothing left to do") { isNothingLeft() }

                // Without anything to do, it does not wait either.
                val other = kdor.enqueue(slowFile("/b.bin", seconds = 15))
                eventually("Work in the background") { hasBestWork() }
                network.status.value = NetworkStatus.Offline
                eventually("Waiting") { other.state.value.status == DownloadStatus.WaitingForNetwork }
                other.pause()
                eventually("Nothing left to do") { isNothingLeft() }
            } finally {
                instrumentation.runOnMainSync { activity.finish() }
            }
        }
    }

    /** All instances share the job or service. */
    @Test
    fun staysWhileAnotherKdorNeedsIt() = test(SystemDownloadNotifier(), SystemBackgroundExecution()) {
        val activity = openApp()
        try {
            val task = kdor.enqueue(slowFile("/a.bin"))
            eventually("Work in the background") { hasBestWork() }
            val other = Kdor {
                name = "other"
                storage = MemoryStorage()
                store = InMemoryDownloadStore()
            }
            other.awaitLoaded()
            other.close()
            delay(1.seconds)
            assertTrue(hasBestWork(), "It has stopped together with the other Kdor")
            task.await()
            eventually("Nothing left to do") { isNothingLeft() }
        } finally {
            instrumentation.runOnMainSync { activity.finish() }
        }
    }

    /** The second job is only there for the case that the app ends in the middle of its work. */
    @Test
    fun secondJobLeavesServiceAlone() {
        if (Build.VERSION.SDK_INT >= 34) return
        test(SystemDownloadNotifier(), SystemBackgroundExecution()) {
            val activity = openApp()
            try {
                val task = kdor.enqueue(slowFile("/a.bin"))
                eventually("Work in the background") { hasBestWork() }
                shell("cmd jobscheduler run -f -u 0 ${context.packageName} ${BackgroundWork.SECOND_JOB_ID}")
                delay(1.seconds)
                assertTrue(hasBestWork())
                assertEquals(DownloadStatus.Completed, task.await().status)
                eventually("Nothing left to do") { isNothingLeft() }
            } finally {
                instrumentation.runOnMainSync { activity.finish() }
            }
        }
    }

    /** After the end of the app, Android may not start the first job for a long time. */
    @Test
    fun secondJobTakesOver() {
        if (Build.VERSION.SDK_INT < 34) return
        test(SystemDownloadNotifier(), OnlyJob) {
            val task = kdor.enqueue(slowFile("/a.bin", seconds = 12))
            task.state.first { it.downloadedBytes > 0 }
            eventually("Both jobs") { job() != null && job(BackgroundWork.SECOND_JOB_ID) != null }
            fun startSecondJob() = shell("cmd jobscheduler run -f -u 0 ${context.packageName} ${BackgroundWork.SECOND_JOB_ID}")
            fun isSecondRunning() =
                scheduler.getPendingJobReason(BackgroundWork.SECOND_JOB_ID) == JobScheduler.PENDING_JOB_REASON_EXECUTING

            startSecondJob()
            delay(1.seconds)
            assertTrue(!isSecondRunning(), "The first job does everything")

            scheduler.cancel(BackgroundWork.JOB_ID)
            delay(1.seconds)
            startSecondJob()
            eventually("The second job") { isSecondRunning() }
            assertEquals(DownloadStatus.Completed, task.await().status)
            eventually("Nothing left to do") { isNothingLeft() }
        }
    }

    /** For example, a push message has started the download. */
    @Test
    fun takesWhatAndroidAllowsUntilUserOpensApp() = test(SystemDownloadNotifier(), SystemBackgroundExecution()) {
        kdor.enqueue(slowFile("/a.bin", seconds = 12))
        eventually("Any work") { job() != null || isServiceRunning() }
        val activity = openApp()
        try {
            eventually("The best work") { hasBestWork() }
        } finally {
            instrumentation.runOnMainSync { activity.finish() }
        }
    }
}
